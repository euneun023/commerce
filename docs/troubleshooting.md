# Troubleshooting

형식: **증상 → 초기 가설 → 확인한 로그·지표 → 배제 과정 → 근본 원인 → 해결 → 재검증 → 재발 방지**.
근거 수준을 각 사례에 표시합니다.

- **[기록]** 당시 커밋/PR/README 기록이 있는 실제 경험
- **[미해결]** 원인 범위만 좁힌 상태
- **[이번 감사에서 발견]** 이 문서 작성 중 코드 검증으로 확인

---

## 1. Karpenter가 만든 EC2가 Node로 등록되지 않음 [미해결]

| 단계 | 내용 |
|---|---|
| 증상 | 부하 테스트 중 Pending Pod 발생 → Karpenter가 EC2를 생성했지만 `kubectl get nodes`에 나타나지 않음 |
| 초기 가설 | ① 노드 IAM Role이 클러스터에 인가되지 않음 ② Karpenter 설정 오류 ③ 네트워크 경로 문제 |
| 확인 | ① `aws_eks_access_entry.karpenter_node`(type `EC2_LINUX`) 존재, 노드 Role에 `AmazonEKSWorkerNodePolicy`·`AmazonEKS_CNI_Policy`·`AmazonEC2ContainerRegistryPullOnly`·`AmazonSSMManagedInstanceCore` 부착 확인 → 배제. EC2 콘솔 시스템 로그에서 `ens5`가 `configuring` 상태에 머무름 |
| 판단 | "EC2 생성 성공"과 "Node 등록 성공"은 별개 단계. 인스턴스가 네트워크 구성을 끝내지 못하면 kubelet이 API 서버에 도달하지 못함 → 조사 범위를 **private subnet 네트워크 경로**로 축소 |
| 현재 상태 | 근본 원인 확정·해결 검증 **안 됨** |

**다음에 확인할 항목 (미검증 체크리스트)**

1. 인스턴스가 뜬 서브넷의 route table에 `0.0.0.0/0 → NAT`가 있는지 (`aws ec2 describe-route-tables --filters Name=association.subnet-id,Values=<subnet>`)
   - `subnetSelectorTerms`가 `karpenter.sh/discovery=eks-mod` 태그로 서브넷을 고르므로, 같은 태그가 **public subnet이나 다른 VPC 서브넷**에 붙어 있으면 의도와 다른 서브넷에 노드가 생성될 수 있음
2. `securityGroupSelectorTerms`가 고르는 SG(노드 SG)가 클러스터 SG와 443/10250 통신을 허용하는지
3. NAT Gateway 상태와 EIP 연결, NACL 기본 허용 여부
4. AL2023 `nodeadm` 로그(`journalctl -u nodeadm-config -u nodeadm-run`) — SSM Session Manager로 접속(SSM 정책 부착됨)
5. VPC CNI가 노드에 IP/prefix를 할당하는지 (`aws-node` 로그, `ipamd.log`)

**재발 방지 아이디어**: 노드 등록 시간(`karpenter_nodeclaims_*` 지표)과 `NodeClaim` 상태 `Registered=False`에 대한 알림 규칙.

---

## 2. Pod Pending / `Too many pods` (ENI 기반 파드 수 제한) [기록]

| 단계 | 내용 |
|---|---|
| 증상 | 노드 CPU·메모리 여유가 있는데 Pod Pending, 이벤트 `0/N nodes are available: Too many pods` |
| 초기 가설 | 리소스 부족 → `kubectl describe node`의 Allocatable 대비 requests 합이 여유 있음을 확인하고 배제 |
| 원인 | EKS VPC CNI는 Pod마다 VPC IP를 할당. 기본 모드에서 Node당 Pod 수 = `ENI 수 × (ENI당 IP − 1) + 2`. t3.medium은 ENI 3 × IP 6 → **17개**. 모니터링 스택·DaemonSet·애드온만으로 상한에 근접 |
| 해결 | VPC CNI `ENABLE_PREFIX_DELEGATION=true`(ENI 슬롯당 /28 prefix = IP 16개), `WARM_PREFIX_TARGET=1`, AL2023 nodeadm `kubelet.config.maxPods: 110` (커밋 `d105588`, `terraform/00-module/eks.tf`) |
| 재검증 | 이후 부하 테스트에서 동일 이벤트가 기록되지 않음(정성적, 수치 기록 없음) |
| 남은 위험 | `maxPods: 110`은 t3.medium의 CPU/메모리로 실제 110개를 수용한다는 뜻이 아님 → requests 기반 스케줄링이 실질 상한. prefix 위임은 서브넷에 연속 /28 블록이 필요하므로 /24 서브넷에서 단편화 시 할당 실패 가능. Karpenter 노드는 NodeClass에 `kubelet.maxPods`가 없어 **관리형 노드그룹과 설정이 다를 수 있음**(미확인) |

---

## 3. HPA는 레플리카를 늘리는데 노드가 늘지 않음 [기록]

| 단계 | 내용 |
|---|---|
| 증상 | HPA가 replicas를 증가시켰지만 Karpenter가 새 노드를 만들지 않음, 기존 노드 CPU는 포화 |
| 원인 | Karpenter·스케줄러는 **실제 사용량이 아닌 requests**로 배치 가능 여부를 계산. requests가 낮아 기존 노드에 "들어간다"고 판단 → 새 Pod가 과밀 배치 |
| 해결 | requests를 관측 사용량에 맞춰 상향(load-test 차트 커밋 `31a5419`~`5f222cd`) |
| 재발 방지 | requests/limits를 VPA recommender 또는 Prometheus `container_cpu_usage_seconds_total` p95 기반으로 주기 점검(미구현) |

---

## 4. Prometheus target DOWN [기록]

- 증상: `/actuator/prometheus` scrape 실패.
- 확인: 실행 중인 이미지가 메트릭 엔드포인트를 추가하기 전 버전, ServiceMonitor selector와 Service label 불일치, Helm stored values로 태그가 꼬임(PR #6).
- 해결: label 정렬, 최신 ECR 태그로 재배포. 이후 이미지 태그를 CD가 커밋하는 GitOps 흐름으로 전환해 "배포된 버전 = Git에 기록된 버전"을 보장.

---

## 5. `terraform destroy` 시 VPC/Subnet 삭제 실패 [기록]

- 원인: AWS LB Controller가 만든 NLB·Target Group·ENI는 Terraform state 밖의 리소스 → VPC 의존성으로 삭제 차단.
- 해결: `destroy-first.sh` — Kubernetes Service/Ingress/TargetGroupBinding 삭제 → finalizer 해제 → Helm 릴리스 제거 → ELB·NAT 소멸 대기 → available ENI 삭제 → `terraform destroy`.
- 한계: 스크립트에 `VPC_ID` 하드코딩(수동 수정 필요), `kubectl delete svc --all -A`는 클러스터 전체 Service를 지우는 파괴적 명령이므로 teardown 전용으로만 사용.

---

## 6. ArgoCD 설치 실패 — ALB webhook readiness [기록]

- 증상: `helm_release.argocd` 설치 중 webhook 호출 실패.
- 원인: AWS LB Controller의 webhook Service는 **Created**였지만 endpoint가 **Ready**가 아니었음.
- 해결: `depends_on = [helm_release.aws_load_balancer_controller]` + `wait = true` + `timeout = 600`.

---

## 7. 메인 API 리소스가 렌더링되지 않음 (Helm 기본값 누락) [이번 감사에서 발견]

| 단계 | 내용 |
|---|---|
| 증상(추정) | `commerce` Application 동기화 후 `api-deploy`, `api-svc`, `api-hpa`가 클러스터에서 사라짐 |
| 확인 | `helm template commerce helm-chart/commerce-api -f values.yaml` 결과에 Deployment/Service/HPA가 **0건** |
| 원인 | 커밋 `31a5419`(2026-04-16)에서 load-test 모드를 위해 템플릿에 `{{- if .Values.api.enabled }}` 조건을 추가했지만, 기본 `values.yaml`에는 `api.enabled` 키가 없음 → nil = false. ArgoCD `prune: true`가 기존 리소스를 삭제 |
| 해결 | `values.yaml`에 `api.enabled: true` 추가 |
| 재검증 | 수정 후 렌더링 결과에 `api-deploy`, `api-svc`, `api-hpa` 생성 확인, load-test 렌더링 결과는 변경 없음 |
| 재발 방지 | CI `helm-validate` 잡에 "메인 앱은 API 워크로드를 반드시 렌더링한다" 가드 추가 |
| 미확인 | 당시 실제 클러스터에서 삭제가 발생했는지(클러스터 접근 불가) |

---

## 8. HPA와 ArgoCD selfHeal의 레플리카 충돌 [이번 감사에서 발견]

- 원인: Deployment가 `replicas: 1`을 명시하고 HPA가 이를 2~3으로 바꾸면, live 상태가 Git과 달라져 `selfHeal`이 1로 되돌릴 수 있음 → 스케일 아웃/인 반복.
- 해결: `api.autoscaling.enabled=true`이면 `replicas` 필드를 렌더링하지 않음(HPA가 단일 소유자).
- 대안: ArgoCD `ignoreDifferences: /spec/replicas`. 차트에서 해결하는 편이 Application마다 설정할 필요가 없어 선택.

---

## 9. RedisDown 알림이 발화할 수 없는 조건 [이번 감사에서 발견]

- 원인: 규칙이 `up{namespace="redis"} == 0`이었으나 Redis는 `commerce` namespace에 배포되고 redis-exporter(metrics)는 꺼져 있음 → 시계열이 없어 알림이 영원히 비어 있음(False negative).
- 해결: kube-state-metrics의 `kube_statefulset_status_replicas_ready{namespace="commerce",statefulset="redis-master"} < 1`.
- 교훈: 알림 규칙은 "장애를 주입했을 때 실제로 발화하는지"까지 확인해야 함 → 장애 주입 리허설 필요(미수행).

---

## 기타 기록된 개선

ClusterIssuer ACME URL/필드 오류 수정 후 staging → prod 전환, IngressRoute 포트·TLS Secret 이름 정렬, PrometheusRule/Loki values YAML 오류, Alertmanager 기본 receiver, ArgoCD `ServerSideApply`로 CRD 동기화, Promtail relabel, Redis PVC `gp3` 명시, Bitnami 이미지 정책 변경 → `bitnamilegacy`, AL2023 전환, AWS 계정 이전 후 ECR 경로 수정.

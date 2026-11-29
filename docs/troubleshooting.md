# Troubleshooting

각 사례는 **증상 → 초기 가설 → 확인한 근거 → 배제 과정 → 원인 → 대응 → 재검증 → 재발 방지 → 남은 한계** 순서로 적었습니다.
근거 수준은 제목에 표시했습니다.

| 표시 | 의미 |
|---|---|
| **[기록]** | 당시 학습 기록(Notion)의 실행 출력·캡처와 Git 커밋/PR이 서로 맞는 실제 경험 |
| **[기록·일부 추정]** | 실행 기록은 있으나 원인 분석 일부가 확정되지 않았거나 사후 정리에 의존 |
| **[미해결]** | 원인 범위만 좁혔고 해결을 재검증하지 못함 |
| **[2026-11 검토에서 발견]** | 구축 이후 코드 검토 중 렌더링·테스트로 확인 |

캡처는 [evidence.md](evidence.md)에 모았습니다. 이 문서의 커밋 해시는 이 저장소 기준입니다.

| # | 사례 | 상태 |
|---|---|---|
| 1 | Karpenter가 만든 EC2가 Node로 등록되지 않음 | 미해결 |
| 2 | Pod Pending / `Too many pods` (ENI 기반 Pod 수 제한) | 해결 |
| 3 | HPA는 늘어나는데 노드는 늘지 않음 | 해결(정성 확인) |
| 4 | Prometheus Target DOWN·404 (이미지 태그, Helm 저장값, 라벨 불일치) | 해결 |
| 5 | ArgoCD에서 모니터링 스택 배포가 Admission Hook 단계에서 멈춤 | 해결(원인 일부 추정) |
| 6 | Traefik HTTPS·Rate Limit·IP AllowList 적용 | 부분 해결 |
| 7 | `terraform destroy` 시 VPC/Subnet 삭제 실패 | 해결 |
| 8 | ArgoCD 설치 실패 (ALB webhook readiness) | 해결 |
| 9 | 메인 API 리소스가 렌더링되지 않음 (Helm 기본값 누락) | 해결(2026-11) |
| 10 | HPA와 ArgoCD selfHeal의 레플리카 충돌 | 해결(2026-11) |
| 11 | RedisDown 알림이 발화할 수 없는 조건 | 해결(2026-11) |

---

## 1. Karpenter가 만든 EC2가 Node로 등록되지 않음 [미해결]

- **증상**: Pending Pod를 보고 Karpenter가 `NodeClaim`을 만들고 EC2도 생성했지만 `kubectl get nodes`에 나타나지 않음. `NodeClaim`은 `Launched=True`, `Registered=Unknown`.
- **초기 가설**: ① Karpenter 컨트롤러 권한 ② 인스턴스 유형 제약 ③ 노드 IAM Role이 클러스터에 인가되지 않음 ④ 네트워크 경로.
- **확인한 근거와 배제 과정**
  1. `EC2NodeClass` 이벤트의 `isn't authorized to call ec2:CreateLaunchTemplate` → 컨트롤러 정책의 액션 이름 오류를 고치자 `ValidationSucceeded=True`, `Ready=True` (①은 해결했지만 등록 실패는 계속됨).
  2. `instance type is not eligible for Free Tier` → 작은 인스턴스 유형으로 유도하고 requests를 낮춤 (②는 해결, 등록 실패는 계속됨).
  3. 노드 Role이 `aws-auth`에 없어서 추가하고 EKS access entry도 확인 (③을 조치했지만 여전히 등록 안 됨).
  4. EC2 콘솔 시스템 로그에서 기본 NIC `ens5`가 `configuring` 상태에 머무는 것을 확인 → 네트워크 계층으로 범위 축소.
  5. Karpenter가 고른 서브넷 2개를 확인해 보니 `MapPublicIpOnLaunch=false`인데 route table은 `0.0.0.0/0 → Internet Gateway`. 공인 IP 없이 IGW 경로만 있어 노드가 EKS API·ECR에 나갈 수 없는 구성이었음.
- **원인(추정)**: Karpenter의 서브넷 선택 결과가 "IGW 경로 + 공인 IP 없음" 서브넷이어서 노드 부팅·등록에 필요한 외부 통신이 불가능. 그때 클러스터에서 재현·확정하지는 못함.
- **대응**: 커밋 `5e78123`(2026-03-12)에서 `karpenter.sh/discovery` 태그를 **private subnet**(NAT 경로)에만 붙이도록 Terraform에 반영.
- **재검증**: 이후 `Registered=True`나 새 노드 Ready를 확인한 기록은 **없음**.
- **재발 방지(계획)**: `NodeClaim` `Registered=False` 지속 알림, 서브넷 선택 태그를 Terraform에서만 관리하고 콘솔 수동 태깅 금지.
- **남은 한계**: 원인 확정 전. 같은 조건으로 다시 만들어 확인하려면 유료 리소스가 필요해 보류.

## 2. Pod Pending / `Too many pods` (ENI 기반 Pod 수 제한) [기록]

- **증상**: `kube-prometheus-stack` 설치 중 일부 Pod가 Pending, 이벤트는 `Too many pods`. 노드 CPU·메모리는 여유가 있었음.
- **초기 가설**: 리소스 부족 → `kubectl describe node`로 Allocatable과 requests 합을 확인해 보니 여유가 있어서 배제.
- **원인**: EKS VPC CNI는 Pod마다 VPC IP를 할당하므로 Node당 Pod 수가 `ENI 수 × (ENI당 IP − 1) + 2`로 제한됨. 소형 노드에서는 모니터링 스택·DaemonSet만으로 상한에 닿음.
- **대응**: 노드를 `t3.medium`으로 조정하고, VPC CNI `ENABLE_PREFIX_DELEGATION=true`, `WARM_PREFIX_TARGET=1`과 AL2023 nodeadm `kubelet.config.maxPods: 110`을 적용 ([`eks.tf`](../terraform/00-module/eks.tf), 커밋 `2cdac3a`).
- **재검증**: 이후 Prometheus·Grafana·API·DB Pod가 모두 Running ([evidence 10](evidence.md#10-podservicemonitor-상태)).
- **재발 방지**: 노드 유형을 바꿀 때 Pod 상한을 계산하고, 모니터링 스택 같은 DaemonSet 수를 고려해 용량을 계획.
- **남은 한계**: `maxPods: 110`은 상한일 뿐이라 실제로는 requests가 배치를 결정함. prefix 위임은 서브넷에 연속된 /28 블록이 필요함. Karpenter 노드에도 같은 kubelet 설정이 적용되는지는 확인하지 않음.

## 3. HPA는 늘어나는데 노드는 늘지 않음 [기록·일부 추정]

- **증상**: CPU 사용률이 높아 HPA가 레플리카를 늘렸지만 Karpenter가 새 노드를 만들지 않음.
- **원인**: 스케줄러와 Karpenter는 실제 사용량이 아니라 **requests**로 배치 가능 여부를 판단함. requests가 낮으면 기존 노드에 "자리가 있다"고 판단해 새 Pod를 과밀 배치함.
- **대응**: load-test 차트에서 requests를 관측 사용량에 맞게 올림(`cpu: 500m` 등, 커밋 `3fd37fa`~`3b097e6`).
- **재검증**: 수치 기록 없이 정성적으로만 확인. 원인 설명은 당시 학습 노트의 개념 정리에 기대고 있음.
- **재발 방지(계획)**: requests를 사용량 p95 기준으로 주기적으로 점검(VPA recommender 등).

## 4. Prometheus Target DOWN·404: 이미지 태그, Helm 저장값, 라벨 불일치 [기록]

세 가지 원인이 겹쳐 있어서 하나씩 지워 가며 확인했습니다(2026-03-16, 원본 PR #6).

- **증상**: Prometheus Targets에서 `commerce-api`가 DOWN, `/actuator/prometheus` scrape 결과 404.
- **가설 1 — 클러스터의 이미지가 최신이 아님**: ECR 최신 태그와 Deployment의 실제 이미지 태그를 비교해 보니 메트릭 엔드포인트가 추가되기 전 이미지가 떠 있었음 → `values.yaml`의 `image.tag`를 최신으로 바꿔 재배포.
- **가설 2 — 값을 바꿔도 반영되지 않음**: `values.yaml`에는 최신 태그가 있는데 실제로는 `latest`로 배포됨 → `helm get values`로 이전 release에 `api.image.tag: ""`가 **저장돼 있던 것**을 확인 → `helm upgrade --install … --reset-values`로 저장값을 무시하고 재배포.
- **가설 3 — Prometheus가 대상을 못 찾음**: Service·Pod·ServiceMonitor의 라벨이 `app: api`와 `app: commerce-api`로 섞여 있었음 → 하나로 통일해 ServiceMonitor → Service → Pod 연결을 맞춤.
- **재검증**: Target UP, `http_request_total` 조회, Grafana 시각화 ([evidence 6~8](evidence.md#6-prometheus-target-up)).
- **재발 방지**: 수동 `helm upgrade`를 그만두고 ArgoCD가 Helm 차트를 렌더링하도록 일원화(2026-03-18~19, 커밋 `bd92619`). 이미지 태그는 CD가 커밋하는 값 하나만 쓰게 함.
- **남은 한계**: 당시에는 메트릭 라벨에 원본 URI를 넣었음. 2026-11 검토에서 라우트 패턴 라벨로 바꿈.

## 5. ArgoCD에서 모니터링 스택 배포가 Admission Hook 단계에서 멈춤 [기록·일부 추정]

- **증상**: 클러스터를 다시 띄운 뒤 ArgoCD로 `kube-prometheus-stack`을 배포하자 `SyncError`가 발생함. 메시지는 `waiting for completion of hook /ServiceAccount/monitoring-kube-prometheus-admission and 1 more hooks`였고, `monitoring` 네임스페이스에 Operator·Grafana Pod가 하나도 생기지 않음. Admission Job이 `already exists` 오류를 내며 반복됨.
- **초기 가설**: ① 이전 배포의 클러스터 범위 리소스(ClusterRole/Binding)와 충돌 ② Operator CRD가 아직 없어서 PreSync hook 이후 단계로 못 넘어감 ③ ArgoCD에 남은 이전 작업 상태.
- **대응(기록된 순서)**: 충돌한 `ClusterRole`·`ClusterRoleBinding` 삭제 → `kubectl patch application monitoring -n argocd --type merge -p '{"operation": null}'`로 작업 상태 초기화 → Operator CRD를 `kubectl apply --server-side`로 먼저 적용 → Application에서 `Replace=true` 옵션 제거 후 다시 동기화.
- **재검증**: `monitoring-kube-prometheus-admission-create` Job이 `1/1`로 완료되고 Pod가 Running으로 바뀜. 이후 두 앱 모두 Synced·Healthy ([evidence 4, 9](evidence.md#4-argocd-애플리케이션-healthysynced)).
- **원인 판단의 한계**: 위 조치를 한 번에 적용해서 **어느 것이 결정적이었는지 따로 검증하지 않음**. 원인 설명은 사후 정리(AI 도움)에 일부 기대고 있음.
- **재발 방지**: 모니터링 Application에 `ServerSideApply=true` 적용(커밋 `e3825c1`, 2026-04-06). CRD가 큰 Operator 차트는 CRD를 먼저 동기화하는 순서를 둠.

## 6. Traefik HTTPS·Rate Limit·IP AllowList 적용 [기록]

2026-04-09 진행(원본 PR #9). 관련 커밋: `5f8cc30`(Let's Encrypt prod), `e286dce`(기존 Ingress 비활성화), `b086d39`(IP AllowList), `7dc31e8`(AllowList 되돌림).

- **증상 1 — 라우팅 혼선**: 기존 ALB Ingress와 Traefik IngressRoute가 같은 도메인을 동시에 잡아 원인 분석이 어려움 → 기존 Ingress를 끄고 IngressRoute 하나로 정리.
- **증상 2 — 인증서 발급 실패**: ClusterIssuer의 ACME 서버 URL·필드명 오류 → 수정 후 staging에서 production 발급으로 전환, Certificate `READY=True`.
- **Rate Limit 검증**: `/healthz`에 요청 200회 반복 → **429** 응답 확인(평균 20, burst 40). 같은 테스트에서 **502도 일부** 나왔는데 원인은 분석하지 않음.
- **IP AllowList 결과**: `office-only`를 켜자 **허용해야 할 사무실 IP에서도 403**이 나옴. 정책은 적용되지만, NLB(instance 모드) 뒤에서 Traefik이 원본 클라이언트 IP를 보지 못한 것으로 판단 → 같은 날 미들웨어를 되돌림.
- **현재 상태**: HTTPS 리다이렉트·인증서·Rate Limit은 동작. IP AllowList는 **미적용**(values로 주입하는 구조만 있음).
- **남은 과제**: `externalTrafficPolicy: Local` 또는 Proxy Protocol로 원본 IP 보존, 502의 원인 분석(백엔드 처리량·readiness).

## 7. `terraform destroy` 시 VPC/Subnet 삭제 실패 [기록]

- **원인**: AWS LB Controller가 만든 NLB·Target Group·ENI는 Terraform state 밖에 있어서 VPC 삭제를 막음.
- **대응**: [`destroy-first.sh`](../terraform/00-module/destroy-first.sh) — Kubernetes Service/Ingress/TargetGroupBinding 삭제 → finalizer 해제 → Helm 릴리스 제거 → ELB·NAT가 사라질 때까지 대기 → available 상태 ENI 삭제 → `terraform destroy`.
- **한계**: `VPC_ID`가 스크립트에 하드코딩돼 있음. `kubectl delete svc --all -A`는 파괴적이라 정리 전용으로만 사용.

## 8. ArgoCD 설치 실패 (ALB webhook readiness) [기록]

- **원인**: AWS LB Controller webhook Service는 생성(Created)됐지만 endpoint가 아직 준비(Ready)되지 않은 상태였음.
- **대응**: `helm_release.argocd`에 `depends_on`, `wait = true`, `timeout = 600`을 걸어 설치 순서를 보장.

## 9. 메인 API 리소스가 렌더링되지 않음 (Helm 기본값 누락) [2026-11 검토에서 발견]

- **확인**: `helm template commerce helm-chart/commerce-api -f values.yaml` 결과에 Deployment·Service·HPA가 0개.
- **원인**: 커밋 `3fd37fa`(2026-04-16)에서 load-test 모드를 위해 템플릿에 `{{- if .Values.api.enabled }}` 조건을 추가했지만, 기본 values에는 `api.enabled` 키가 없었음(nil = false). ArgoCD `prune: true`라 실제 클러스터에서는 리소스가 삭제됐을 수 있음(당시 클러스터 상태는 확인 불가).
- **대응·재발 방지**: `api.enabled: true` 추가, CI에 "메인 앱은 API 워크로드를 반드시 렌더링한다" 가드 추가. 수정 후 렌더링 결과 3종이 생성되고, load-test 렌더링은 변하지 않음을 확인.

## 10. HPA와 ArgoCD selfHeal의 레플리카 충돌 [2026-11 검토에서 발견]

- **원인**: Deployment가 `replicas: 1`을 명시하고 있어서, HPA가 늘린 값을 selfHeal이 Git 값으로 되돌릴 수 있음.
- **대응**: HPA가 켜져 있으면 `replicas`를 렌더링하지 않음(대안: ArgoCD `ignoreDifferences`).

## 11. RedisDown 알림이 발화할 수 없는 조건 [2026-11 검토에서 발견]

- **원인**: 규칙이 `up{namespace="redis"} == 0`이었지만, Redis는 `commerce` 네임스페이스에 있고 exporter도 꺼져 있어서 해당 시계열이 존재하지 않았음.
- **대응**: kube-state-metrics의 `kube_statefulset_status_replicas_ready{namespace="commerce",statefulset="redis-master"} < 1`로 변경. 장애를 실제로 주입해 발화를 확인하는 테스트는 하지 않음.

---

### 기타 기록된 개선
PrometheusRule·Loki values의 YAML 오류, Alertmanager 기본 receiver 추가, Promtail relabel 수정, Redis PVC에 `gp3` 명시, Bitnami 이미지 정책 변경에 따른 `bitnamilegacy` 전환, AL2023 노드 전환, AWS 계정 이전 후 ECR 경로 수정.

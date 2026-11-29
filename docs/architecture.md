# Architecture

> 기준: `main` 브랜치 코드. "구현"은 코드/설정이 존재함을, "검증"은 실행 기록·PR·커밋으로 동작이 확인됨을 뜻합니다.

## 1. 네트워크 (terraform/00-module/vpc.tf)

| 구성 | 값 | 설계 의도 |
|---|---|---|
| VPC | `10.10.0.0/16`, DNS hostname/support 활성 | EKS 노드 DNS 등록 |
| AZ | `ap-northeast-2a`, `ap-northeast-2c` | 최소 2AZ (EKS 컨트롤 플레인 요구) |
| Public Subnet | `10.10.1.0/24`, `10.10.2.0/24`, 태그 `kubernetes.io/role/elb=1` | 인터넷 대면 NLB 배치 |
| Private Subnet | `10.10.101.0/24`, `10.10.102.0/24`, 태그 `internal-elb=1`, `karpenter.sh/discovery=eks-mod` | 노드(관리형 노드그룹 + Karpenter) 배치 |
| NAT | `single_nat_gateway = true` | 비용 절감. 2a의 NAT 장애 시 양 AZ 노드 egress 동시 중단(SPOF) |

```mermaid
flowchart TB
  igw[Internet Gateway]
  subgraph az1[AZ 2a]
    pub1[Public 10.10.1.0/24<br/>NAT GW, NLB]
    prv1[Private 10.10.101.0/24<br/>EKS Nodes]
  end
  subgraph az2[AZ 2c]
    pub2[Public 10.10.2.0/24<br/>NLB]
    prv2[Private 10.10.102.0/24<br/>EKS Nodes]
  end
  igw --- pub1
  igw --- pub2
  prv1 -->|0.0.0.0/0| pub1
  prv2 -->|0.0.0.0/0 cross-AZ| pub1
```

Private Subnet의 기본 경로는 모두 단일 NAT로 향합니다. 노드가 ECR/EKS API/STS에 접근하는 경로가 이 NAT 하나에 의존하므로, **신규 노드 부팅·등록 단계는 NAT·라우팅·보안그룹 상태에 직접 영향을 받습니다**([troubleshooting #1](troubleshooting.md)).

## 2. EKS (terraform/00-module/eks.tf)

- `terraform-aws-modules/eks/aws ~> 20.0`, Kubernetes 1.31, 엔드포인트 public+private, IRSA 활성, `authentication_mode = API_AND_CONFIG_MAP`.
- 관리형 노드그룹 `default-v9`: t3.medium, AL2023, ON_DEMAND, desired 2 / min 1 / max 3, private subnet.
- VPC CNI: `ENABLE_PREFIX_DELEGATION=true`, `WARM_PREFIX_TARGET=1`, kubelet `maxPods: 110`(nodeadm NodeConfig).
- 애드온: coredns, kube-proxy, vpc-cni, aws-ebs-csi-driver(IRSA), gp3 StorageClass, metrics-server.
- Helm 릴리스(Terraform `helm_release`): AWS LB Controller(IRSA) → ArgoCD → cert-manager → Traefik, Karpenter CRD → Karpenter.
  의존 순서를 `depends_on` + `wait = true`로 강제합니다(ALB webhook 준비 전 설치 실패 방지).

## 3. 오토스케일링

```mermaid
sequenceDiagram
  participant M as metrics-server
  participant H as HPA (api-hpa)
  participant S as kube-scheduler
  participant K as Karpenter
  participant E as EC2
  M->>H: Pod CPU 사용률
  H->>H: 사용률 > 60% (requests 대비)
  H->>S: replicas 증가 (max 3)
  S-->>S: requests 합으로 노드 배치 시도
  S->>K: Unschedulable Pod 발생
  K->>K: requests 기준 bin-packing, NodePool 제약(t3.medium/large, spot·on-demand, 2a/2c, cpu 8)
  K->>E: CreateFleet
  E-->>S: 노드 Ready 후 Pod 배치
```

- HPA는 **사용량/requests 비율**로 레플리카를 늘리고, Karpenter는 **Pending Pod의 requests 합**으로 노드 필요성을 판단합니다. 두 기준이 다르기 때문에 requests가 실제 사용량보다 낮으면 "HPA는 늘어나는데 노드는 늘지 않는" 현상이 생깁니다([troubleshooting #3](troubleshooting.md)).
- HPA가 켜진 경우 Deployment에서 `replicas`를 렌더링하지 않습니다. ArgoCD `selfHeal`이 HPA가 조정한 레플리카 수를 Git 값으로 되돌리는 충돌을 막기 위함입니다.
- `disruption.consolidationPolicy: WhenEmptyOrUnderutilized`, `consolidateAfter: 30s` → 비용 절감 ↔ 잦은 재배치. `api` PDB는 없음(load-test 모드에만 존재).

## 4. GitOps

| Application | Source | Namespace | 비고 |
|---|---|---|---|
| commerce | `helm-chart/commerce-api` + `values.yaml` | commerce | API, MariaDB 서브차트, Traefik CRD, ServiceMonitor, PrometheusRule |
| commerce-load-test | 같은 차트 + `values.load-test.yaml` | load-test | API 비활성, 부하 테스트 전용 워크로드·HPA·PDB |
| redis | Bitnami redis 19.6.4 + `$values/argocd/values/redis-values.yaml` | commerce | multi-source |
| monitoring | kube-prometheus-stack | monitoring | Alertmanager → Slack(`api_url_file`) |
| loki / promtail | Grafana charts | logging | Grafana 데이터소스로 연결 |

모든 Application이 `automated: {prune: true, selfHeal: true}`입니다. **Git에서 리소스가 사라지면 클러스터에서도 삭제**되므로 차트 렌더링 결과 자체가 배포 계약입니다. CI의 렌더링 가드가 이를 검사합니다.

## 5. 관측성

| 신호 | 수집 | 비고 |
|---|---|---|
| HTTP(표준) | `http_server_requests_seconds_*` (Spring Actuator) | PrometheusRule 5xx 비율·p95 |
| HTTP(커스텀) | `http_request_total{path,status}` | path는 라우트 패턴으로 기록(cardinality 제한) |
| 캐시/DB | `cache_miss_total`(@Cacheable 본문에서 기록), `cache_gets_total{result}`(Redis cache statistics), `db_query_latency_seconds` | `cache_hit_total`은 프록시 단계 적중을 잡을 수 없어 증가하지 않음 → `cache_gets_total{result="hit"}` 사용 |
| Redis 가용성 | `kube_statefulset_status_replicas_ready` (kube-state-metrics) | redis-exporter는 비활성 |
| 로그 | Promtail → Loki → Grafana | 애플리케이션 로그 구조화(JSON)는 미적용 |

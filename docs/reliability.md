# Reliability

## 1. SLI / SLO 현황

| 구분 | 현재 상태 |
|---|---|
| SLI | `http_server_requests_seconds_count`(가용성), `http_server_requests_seconds_bucket`(지연)를 PrometheusRule에서 사용 |
| 알림 임계값 | 5xx 비율 > 5% (5m), p95 > 200ms (5m), Redis Ready 레플리카 < 1 (2m) |
| SLO / Error Budget | **정의하지 않음**. 측정 기간·목표치·소진 정책 없음 |
| 실제 측정값 | **기록 없음** (Grafana 대시보드 export·k6 결과 미보관) |

**제안 SLO (미적용·설계안)** — 가용성 99.5%/30일(허용 다운타임 약 3.6시간), `/healthz` 제외 요청의 p95 < 300ms.
알림은 단일 임계값 대신 multi-window burn rate(예: 1h·5m 창에서 14.4배 소진)로 전환하면 짧은 스파이크 노이즈를 줄일 수 있습니다.

## 2. 장애 모드와 현재 대응

| 장애 | 영향 | 현재 대응 | 공백 |
|---|---|---|---|
| API Pod 크래시 | 일부 요청 실패 | liveness/readiness `/healthz`, HPA min 1 | min 1이면 단일 Pod 재시작 동안 전체 중단. PDB 없음 |
| 노드 장애 / Spot 회수 | 노드 위 Pod 전부 재스케줄 | Karpenter가 새 노드 생성 | **interruption 처리 불완전**(아래) |
| AZ 장애 | 노드 절반 + NAT(2a) | 2AZ 서브넷 | single NAT라 2a 장애 시 2c 노드 egress도 중단 |
| Redis 중단 | `/dbz` 캐시 미스 → 예외 가능 | RedisDown 알림 | 캐시 장애 시 DB fallback/timeout 설정 없음(Spring 기본 동작에 의존, **미테스트**) |
| MariaDB 중단 | `/dbz` 실패 | 없음 | 백업·복구 절차 없음, standalone |
| 설정 회귀 | 리소스 삭제(prune) | CI 렌더링 가드 | ArgoCD sync 실패 알림 없음 |

## 3. Spot 중단 대응

현재 구성:
- NodePool이 `spot`과 `on-demand`를 모두 허용.
- `aws_sqs_queue.karpenter`를 만들고 `settings.interruptionQueue`로 전달.

**빠진 부분 (코드로 확인)**:
1. Spot Interruption Warning / Rebalance Recommendation / Instance State-change / Scheduled Change 이벤트를 SQS로 보내는 **EventBridge 규칙이 없음**.
2. Karpenter 컨트롤러 IAM 정책에 `sqs:ReceiveMessage`, `sqs:DeleteMessage`, `sqs:GetQueueUrl`, `sqs:GetQueueAttributes`가 **없음**.

결과적으로 Spot 2분 예고를 받아 노드를 미리 cordon/drain 하지 못하고, 회수 후 재스케줄에 의존합니다. 수정 설계안(**미적용·미검증**, 적용 시 비용 발생 없음):

```hcl
resource "aws_cloudwatch_event_rule" "karpenter_spot" {
  name          = "${module.eks_mod.cluster_name}-spot-interruption"
  event_pattern = jsonencode({ source = ["aws.ec2"], "detail-type" = ["EC2 Spot Instance Interruption Warning"] })
}
resource "aws_cloudwatch_event_target" "karpenter_spot" {
  rule = aws_cloudwatch_event_rule.karpenter_spot.name
  arn  = aws_sqs_queue.karpenter.arn
}
# + Rebalance Recommendation, Instance State-change, AWS Health 규칙
# + aws_sqs_queue_policy (events.amazonaws.com SendMessage 허용)
# + 컨트롤러 정책에 sqs:ReceiveMessage/DeleteMessage/GetQueueUrl/GetQueueAttributes (Resource = 큐 ARN)
```

검증 방법: AWS FIS `aws:ec2:send-spot-instance-interruptions`로 테스트 노드에 중단 신호 → Karpenter 로그의 `interruption` 처리 → 대체 노드 선 생성 여부 확인.

## 4. 백업·복구

- MariaDB: PVC(gp3, 1Gi) 단일 볼륨. **백업 미구성.** 제안: `mariadb-dump` CronJob → S3, 또는 EBS 스냅샷(Data Lifecycle Manager). 복구 리허설로 RTO/RPO 측정.
- Terraform state: 로컬 파일. 유실 시 리소스 import가 필요 → S3 versioning backend 권장.

## 5. 장애 대응 순서 (Runbook 초안)

1. **알림 확인**: 어떤 규칙인지, 시작 시각, 영향 범위(namespace/service).
2. **배포 연관성**: 시작 직전 ArgoCD sync 기록과 `values.yaml` 태그 커밋 확인 → 의심되면 Git revert로 롤백(GitOps에서는 클러스터 직접 수정보다 Git 되돌리기).
3. **계층별 확인**: Pod 상태/이벤트 → 노드 상태(`NodeClaim`, `Too many pods`) → 의존성(Redis/MariaDB Ready) → Ingress(Traefik 로그, 429 비율).
4. **로그 상관**: Grafana Explore에서 같은 시간대 Loki `{namespace="commerce"}` 조회.
5. **복구 후**: 타임라인·원인·재발 방지 항목을 [troubleshooting.md](troubleshooting.md) 형식으로 기록.

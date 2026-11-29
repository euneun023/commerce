# Cost Optimization

> 실제 청구 금액은 기록하지 않았습니다. 아래는 구성 선택과 그 비용 영향(정성)이며 수치 절감 효과는 **측정하지 않았습니다**.

| 결정 | 비용 효과 | 감수한 위험 |
|---|---|---|
| `single_nat_gateway = true` | NAT 시간당 요금·데이터 처리 요금을 AZ 수만큼 내지 않음 | NAT AZ 장애 시 전체 egress 중단, cross-AZ 데이터 전송 요금 |
| t3.medium 관리형 노드그룹 (desired 2) + Karpenter t3.medium/large | 작은 기본 용량, 필요 시만 확장 | burstable CPU 크레딧 소진 시 성능 저하 |
| Karpenter spot 허용 + consolidation 30s | 유휴 노드 빠른 정리, spot 단가 | spot 회수, 잦은 Pod 재배치(interruption 처리 미완성) |
| 클러스터 내부 MariaDB/Redis | RDS/ElastiCache 상시 요금 없음 | HA·백업 직접 책임 |
| NLB 1개 + Traefik | Ingress마다 ALB를 만들지 않음 | Traefik 단일 replica(SPOF) |
| `destroy-first.sh` | 실습 후 완전 삭제로 유휴 과금 방지 | 재구축 시간 |
| 모니터링 리소스 requests/limits 축소 | 노드 수 절약 | 메트릭 보존·쿼리 성능 제한 |

## 비용 상시 발생 리소스 (켜 두면 시간당 과금)

EKS 컨트롤 플레인, NAT Gateway, NLB, EC2 노드, EBS 볼륨(PVC), Elastic IP, CloudWatch 로그 그룹, ECR 저장소.

## 개선 아이디어

- 실습 시간 외 `desired_size` 축소 또는 스케줄 기반 destroy
- Graviton(t4g) 노드 검토(이미지 multi-arch 빌드 필요)
- VPC Endpoint(ECR, S3, STS)로 NAT 데이터 처리량 감소 — Endpoint 자체 시간당 요금과 비교 필요
- AWS Budgets 알림, Cost Allocation Tag(`project = eks-mod` 이미 적용)

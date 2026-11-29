# Engineering Decisions

각 항목: 문제 → 고려한 대안 → 선택 → 이유 → 단점·운영 한계 → 검증 → 개선 방향.
"사후 비교"라고 표시한 대안은 구축 당시가 아니라 문서화 시점에 비교한 것입니다.

## ADR-1. Terraform + 공식 커뮤니티 모듈

- **문제**: 클러스터를 반복해서 만들고 지우면서(비용 때문에 상시 운영 불가) 동일한 환경을 재현해야 함.
- **대안**: eksctl(빠르지만 VPC·IAM·Helm 애드온을 한 곳에서 관리하기 어려움), 콘솔 수동, 모듈 없는 raw 리소스(`terraform/01-no-module`에 초기 시도가 남아 있음).
- **선택**: `terraform-aws-modules/vpc ~> 5.0`, `eks ~> 20.0`, `helm_release`로 애드온까지 한 번에.
- **단점**: 모듈 내부 리소스가 많아 plan 해석이 어렵고, helm provider v3 문법 변경 같은 상위 버전 파급을 받음. `versions.tf`의 provider 제약이 `>=`라 재현성이 lock 파일에만 의존.
- **개선**: provider 버전 상한(`~>`), S3 remote state, `terraform plan` CI.

## ADR-2. GitOps(ArgoCD) + 이미지 태그 커밋

- **문제**: "현재 클러스터에 어떤 버전이 떠 있는가"를 항상 Git으로 답할 수 있어야 함(target DOWN 사례가 계기).
- **대안**: CI에서 `helm upgrade`(push 방식) — CI에 클러스터 자격증명이 필요하고 drift를 감지하지 못함. ArgoCD Image Updater(사후 비교) — 태그 커밋을 자동화하지만 구성 요소가 하나 더 늘어남.
- **선택**: CD가 `values.yaml`의 태그를 커밋하고 ArgoCD가 pull.
- **단점**: 봇 커밋이 이력의 약 1/4을 차지, 동시 실행 시 push 충돌 → `concurrency`로 직렬화. 태그 치환이 `sed`라 YAML 구조 변경에 취약 → 4칸 들여쓰기 `tag:`로 범위를 제한, 장기적으로 `yq`.
- **검증**: Actions 기록에서 CD 성공 후 이미지 태그 커밋이 연속으로 생성됨(34건의 봇 커밋).

## ADR-3. Karpenter (vs Cluster Autoscaler)

- **문제**: 부하 테스트 중 노드를 빠르게 늘리고, 끝나면 줄여 비용을 아끼고 싶음.
- **대안**: Cluster Autoscaler(관리형 노드그룹 크기 조절, ASG 단위라 인스턴스 유형 다양화가 번거로움).
- **선택**: Karpenter 1.8.1 + NodePool(t3.medium/large, spot·on-demand, cpu limit 8), consolidation 30s.
- **단점**: IAM 컨트롤러/노드 Role, access entry, discovery 태그, SQS 등 구성 요소가 많고 하나라도 틀리면 "EC2는 생겼는데 노드가 아님" 같은 진단이 어려운 실패가 남(사례 #1).
- **남은 과제**: interruption 처리(EventBridge 규칙 + SQS 권한)가 빠져 있음 → [reliability.md](reliability.md).

## ADR-4. Traefik IngressRoute (vs ALB Ingress)

- **문제**: HTTPS 강제, rate limit, IP allowlist를 선언적으로 관리.
- **대안**: ALB Ingress + WAF(관리형이지만 WAF 비용, 규칙이 AWS 콘솔/IaC로 분산).
- **선택**: NLB(instance target) → Traefik, Middleware CRD(`redirect-https`, `api-ratelimit`, `office-only`).
- **단점**: NLB instance 모드에서는 원본 IP가 보존되지 않음 — 실제로 IP AllowList를 켜자 허용해야 할 사무실 IP도 403이 되어 되돌림([사례 6](troubleshooting.md#6-traefik-httpsrate-limitip-allowlist-적용-기록)). `externalTrafficPolicy: Local` 또는 Proxy Protocol 필요.

## ADR-5. 클러스터 내부 MariaDB/Redis (vs RDS/ElastiCache)

- **선택 이유**: 학습·비용. Helm 서브차트와 `existingSecret`으로 Secret 분리까지 연습.
- **단점(중요)**: 백업·PITR·Multi-AZ·자동 페일오버가 없음. EBS gp3 1Gi 단일 볼륨, standalone. API가 DB **root 계정**으로 접속.
- **운영 서비스라면**: RDS(Multi-AZ) + Read Replica + IAM 인증 또는 Secrets Manager 로테이션, ElastiCache. 이 프로젝트에서 Read Replica와 지연 시나리오는 **구현·테스트하지 않았음**.

## ADR-6. 테스트 계층 분리

- **문제**: 유일한 테스트(`contextLoads`)가 DB 연결을 요구해 CI가 `-x test`로 테스트를 아예 건너뜀.
- **선택**: `@WebMvcTest`·Spring 캐시 슬라이스·필터 단위 테스트를 기본 `test`로, DB가 필요한 테스트는 `@Tag("integration")` + `integrationTest` 태스크로 분리. 새 의존성 추가 없음.
- **대안**: Testcontainers(사후 비교) — 실제 MariaDB/Redis로 검증 가능하지만 CI 시간 증가, Docker 필요.

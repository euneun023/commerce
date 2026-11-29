# Security

공개 저장소용 요약입니다. 실제 값이나 상세 감사 결과는 포함하지 않습니다.

## 1. 적용된 통제

| 영역 | 통제 | 위치 |
|---|---|---|
| Secret | Helm에 평문 비밀번호 없음, `existingSecret` 참조 | `values.yaml`, `argocd/values/*` |
| Secret | Slack webhook을 Secret 파일 마운트(`api_url_file`) | `monitoring-values.yaml` |
| Secret | `.env`, `*.tfstate*`, `*.tfvars`, `*.pem`, `*.key` gitignore | `.gitignore` |
| 네트워크 | 노드는 private subnet, NLB만 public | `vpc.tf`, `eks.tf` |
| Ingress | HTTP→HTTPS 리다이렉트, Let's Encrypt 인증서, rate limit 20/40 | `traefik-*.yaml` |
| Ingress | `/actuator/*` 외부 경로 차단, health 상세 `when-authorized` | `traefik-ingressroute.yaml`, `application.yml` |
| 관측 | 메트릭 path 라벨을 라우트 패턴으로 제한(무작위 URI로 인한 cardinality 폭증 방지) | `HttpMetricsFilter.java` |
| IAM | IRSA로 EBS CSI, LB Controller, Karpenter 권한 분리 | `eks.tf`, `karpenter-iam.tf` |
| 공급망 | CI·CD 워크플로 `permissions` 명시 | `.github/workflows/*` |

## 2. 알려진 약점과 개선 방향

| 우선순위 | 항목 | 개선 |
|---|---|---|
| High | CD가 장기 AWS Access Key(`secrets.AWS_ACCESS_KEY_ID`) 사용 | GitHub OIDC + `sts:AssumeRoleWithWebIdentity`, 리포지토리·브랜치 조건, ECR push 권한만 |
| High | EKS 퍼블릭 엔드포인트 `0.0.0.0/0` | `cluster_endpoint_public_access_cidrs` 제한 또는 private 전용 |
| Medium | API가 DB `root` 계정 사용, `ddl-auto: update`, `show-sql: true` | 앱 전용 계정·최소 권한, 마이그레이션 도구(Flyway), 운영 프로파일 분리 |
| Medium | Karpenter 컨트롤러 정책 `Resource = "*"`(ec2:TerminateInstances, iam:PassRole 포함) | 태그 조건(`aws:ResourceTag/karpenter.sh/nodepool`), PassRole 대상 Role 지정 |
| Medium | `/slow-test`, `/error-test` 엔드포인트가 외부 공개 | 테스트 프로파일 한정 또는 내부 전용 경로 |
| Medium | ArgoCD 서버 LB 어노테이션 internet-facing(현재 Service type ClusterIP) | 사용 시 SSO·IP 제한 |
| Low | GitHub Actions를 태그(`@v4`)로 고정 | 커밋 SHA 고정 + Dependabot |
| Low | Traefik IP allowlist가 NLB 뒤 원본 IP를 보지 못함(실제 확인, 현재 미적용) | `externalTrafficPolicy: Local` 또는 Proxy Protocol |

## 3. 저장소 위생

- 과거 이력에 로컬 개발용 DB 비밀번호와 Terraform state가 커밋된 적이 있어 현재 파일에서 제거했고, **공개 전 Git 이력 전체에서도 제거·치환**했습니다(커밋 `ba956ba`, `6f85023`, `faf896c`, `0a6e89c`, `be4504b`).
- 한때 공개 이력에 있었던 값이므로 폐기된 것으로 간주하고 재사용하지 않습니다.
- 사무실 IP allowlist는 공개 values에서 제거하고 `traefik.officeAllowList`로 외부 주입하도록 변경했습니다.

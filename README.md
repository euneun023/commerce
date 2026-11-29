# commerce — EKS GitOps 인프라 구축·운영 실습 프로젝트

> Spring Boot API 하나를 **Terraform으로 만든 AWS EKS** 위에 **GitHub Actions → ECR → ArgoCD(GitOps)** 로 배포하고,
> **Karpenter/HPA 오토스케일링, Prometheus·Grafana·Loki 관측, Traefik·cert-manager TLS** 까지 직접 구성한 개인 인프라 프로젝트입니다.
> 애플리케이션 기능보다 **인프라 설계 → 배포 자동화 → 장애 분석 → 재발 방지** 과정을 기록하는 데 목적이 있습니다.

| 핵심 역량 | 근거 |
|---|---|
| IaC로 VPC/EKS/애드온 일괄 프로비저닝 | [`terraform/00-module`](terraform/00-module) |
| GitOps 배포 자동화 (이미지 태그 자동 커밋 → ArgoCD auto-sync) | [`cd.yml`](.github/workflows/cd.yml), [`argocd/apps/helm`](argocd/apps/helm), Actions 실행 기록(CD 40회 중 39회 성공, 최근 100건 기준) |
| 노드·파드 오토스케일링 문제 분석 (ENI `maxPods`, requests 기반 스케줄링) | [장애 원인 분석 및 해결 사례](docs/troubleshooting.md) |
| 관측성 (커스텀 메트릭, 알림 규칙, 로그 수집) | [`CustomMetrics.java`](src/main/java/com/example/commerce/global/CustomMetrics.java), [`prometheus-rule.yaml`](helm-chart/commerce-api/templates/prometheus-rule.yaml) |
| GitOps 회귀 탐지·재발 방지 (Helm 렌더링 가드) | [Helm 렌더링 회귀 분석](docs/troubleshooting.md#7-메인-api-리소스가-렌더링되지-않음-helm-기본값-누락-이번-감사에서-발견) |

**대표 문제 해결 사례** — 부하 테스트 중 CPU/메모리 여유가 있는데도 `Too many pods`로 Pod가 Pending → EKS VPC CNI의 ENI당 IP 수 제한이 Node당 Pod 수 상한을 결정한다는 점을 확인 → `ENABLE_PREFIX_DELEGATION` + kubelet `maxPods` 조정.

[장애 원인 분석 및 해결 사례 더 보기 →](docs/troubleshooting.md#2-pod-pending--too-many-pods-eni-기반-파드-수-제한-기록) — 이 사례를 포함해 노드 등록 실패, HPA·Karpenter 확장, Helm 렌더링 회귀 등 9건

**상세 기술 문서**: [아키텍처](docs/architecture.md) · [기술 선택](docs/engineering-decisions.md) · [장애 사례](docs/troubleshooting.md) · [신뢰성](docs/reliability.md) · [보안](docs/security.md) · [비용](docs/cost-optimization.md) · [검증](docs/validation.md)

---

## 1. 아키텍처 (실제 구현 기준)

```mermaid
flowchart LR
  dev[Developer] -->|git push dev/main| gh[GitHub]
  subgraph GHA[GitHub Actions]
    ci[CI: gradle build + unit test<br/>docker build, helm lint/guard]
    cd[CD: build → ECR push →<br/>values.yaml image.tag 커밋]
  end
  gh --> ci
  gh --> cd
  cd -->|push image| ecr[(Amazon ECR)]
  cd -->|"commit image tag (skip ci)"| gh

  subgraph AWS[AWS ap-northeast-2 · Terraform 관리]
    subgraph VPC[VPC 10.10.0.0/16 · 2 AZ]
      subgraph pub[Public Subnet x2]
        nlb[NLB<br/>AWS LB Controller]
        nat[NAT Gateway x1]
      end
      subgraph priv[Private Subnet x2]
        subgraph EKS[EKS 1.31]
          argo[ArgoCD]
          traefik[Traefik<br/>IngressRoute·RateLimit]
          api[commerce-api<br/>Deployment + HPA]
          maria[(MariaDB<br/>Bitnami StatefulSet)]
          redis[(Redis<br/>Bitnami standalone)]
          mon[kube-prometheus-stack<br/>Loki · Promtail]
          karp[Karpenter]
          cm[cert-manager]
        end
      end
    end
  end
  argo -->|watch main| gh
  argo -->|sync Helm| api
  ecr -->|pull| api
  user[Client] -->|HTTPS| nlb --> traefik --> api
  api --> redis
  api --> maria
  mon -->|scrape /actuator/prometheus| api
  mon -->|Slack 알림| slack[Slack]
  karp -->|EC2 생성 spot/on-demand| priv
  cm -->|Let's Encrypt HTTP-01| traefik
```

- 데이터 계층은 **클러스터 내부 MariaDB(standalone)** 와 **Redis(standalone)** 입니다. RDS/ElastiCache·Read Replica는 **구현하지 않았습니다.**
- Terraform은 로컬에서 수동 `apply`합니다(state는 로컬, remote backend 미적용).
- [인프라 구성 및 아키텍처 상세 →](docs/architecture.md)

## 2. 요청·배포 흐름

1. **요청**: Client → NLB(AWS LB Controller가 Traefik Service로 생성) → Traefik `websecure` → `api-ratelimit`(평균 20 rps, burst 40) → `api-svc` → Pod.
   `/actuator/*` 는 외부 IngressRoute에서 제외되고 Prometheus는 클러스터 내부 Service로 수집합니다.
2. **캐시**: `GET /dbz` → `@Cacheable("productCount")`(Redis, TTL 60s) → 미스 시 MariaDB `count()` + `db_query_latency_seconds` 기록.
3. **배포**: `main` push → CD가 이미지 빌드·ECR push → `values.yaml`의 `api.image.tag`를 커밋 SHA로 갱신·커밋 → ArgoCD(`automated: prune, selfHeal`)가 변경 감지 후 롤아웃.

## 3. 기술 선택 이유 (요약)

| 문제 | 선택 | 고려한 대안 | 트레이드오프 |
|---|---|---|---|
| 클러스터·애드온 재현성 | Terraform + `terraform-aws-modules` | eksctl, 콘솔 수동 | 모듈 버전 업그레이드 시 파급이 큼, state 관리 필요 |
| 배포 상태 일치 | ArgoCD GitOps | Actions에서 `helm upgrade` 직접 실행 | 클러스터 자격증명을 CI에 주지 않아도 됨 ↔ 태그 커밋으로 Git 이력이 늘어남 |
| 노드 확장 | Karpenter | Cluster Autoscaler | 노드그룹 없이 인스턴스 유형 선택 ↔ IAM·SQS·서브넷 태그 등 설정 요소가 많음 |
| Ingress | Traefik(IngressRoute, Middleware) | ALB Ingress | RateLimit/IP AllowList를 CRD로 관리 ↔ NLB 뒤 원본 IP 보존 이슈 |
| 데이터 | 클러스터 내부 MariaDB/Redis | RDS, ElastiCache | 비용 절감·학습 목적 ↔ 백업/HA/페일오버 직접 책임 |

[기술 선택 이유 및 대안 비교 →](docs/engineering-decisions.md)

## 4. 기능·검증 상태

| 항목 | 상태 | 근거 |
|---|---|---|
| Terraform VPC/EKS/Karpenter/ArgoCD/Traefik/cert-manager | 구현·실제 apply 이력 있음 | 과거 커밋된 tfstate에 EKS·NAT·노드그룹 리소스 기록(현재 클러스터 존재 여부는 미확인) |
| GitHub Actions → ECR → ArgoCD | 운영(실행 기록 있음) | Actions 174회 실행, 최근 100건 중 CD 39/40 성공 |
| HPA + Karpenter | 구현·부하 테스트 중 동작 확인(정성) | [ENI 파드 제한·HPA–Karpenter 분석](docs/troubleshooting.md#2-pod-pending--too-many-pods-eni-기반-파드-수-제한-기록) |
| Prometheus/Grafana/Alertmanager→Slack, Loki/Promtail | 구현 | PR #6(target UP, 메트릭 조회 확인), PR #8 |
| Traefik HTTPS·RateLimit·IP AllowList | 구현·동작 확인 | PR #9(429, 403 응답 확인) |
| k6 부하 테스트 | 스크립트 구현, **결과 수치 미기록** | [`load-test/k6-ramp-test.js`](load-test/k6-ramp-test.js) |
| Spot 인스턴스 중단 대응 | **불완전** — SQS 큐만 생성, EventBridge 규칙·SQS 권한 없음 | [Spot 중단 대응 분석](docs/reliability.md#3-spot-중단-대응) |
| Helm 환경별 values(dev/prod) | 파일만 존재, **ArgoCD는 `values.yaml`만 사용** | [`commerce-app.yaml`](argocd/apps/helm/commerce-app.yaml) |
| SLI/SLO | **SLO 미정의**, 알림 임계값(5xx>5%, p95>200ms)만 존재 | [SLI/SLO 현황](docs/reliability.md#1-sli--slo-현황) |
| RDS Read Replica, Redis 장애·Replica 지연 시나리오 | **미구현·미수행** | — |
| 신규 노드 등록 실패 | **원인 범위 축소까지, 해결 미검증** | [노드 등록 실패 분석](docs/troubleshooting.md#1-karpenter가-만든-ec2가-node로-등록되지-않음-미해결) |

## 5. CI/CD 및 운영 자동화

- **CI** (`ci.yml`): `./gradlew build`(단위 테스트 포함) → Docker 빌드 → `helm lint` + **API 워크로드 렌더링 가드**.
- **CD** (`cd.yml`): (공개 저장소에서는 저장소 변수 `ENABLE_CD=true`일 때만 실행) 브랜치별 `concurrency` 직렬화 → 빌드·테스트 → ECR push → `api.image.tag`만 치환 후 커밋(`[skip ci]` + `paths-ignore`로 루프 방지).
- **Teardown** (`destroy-first.sh`): Kubernetes 컨트롤러가 만든 NLB/ENI를 먼저 정리한 뒤 `terraform destroy`.
- [CI/CD 및 배포 자동화 과정 →](docs/architecture.md#4-gitops)

## 6. 보안·비용 요약

- Secret은 Helm에 평문으로 두지 않고 `existingSecret`으로 참조, Slack webhook은 `api_url_file`로 Secret 마운트.
- `/actuator` 외부 차단, health 상세는 `when-authorized`, 메트릭 라벨 cardinality 제한.
- 비용: NAT Gateway 1개(single NAT), t3 계열, Spot 허용, 데이터 계층 클러스터 내부 운영. 단, single NAT는 AZ 장애 시 SPOF.
- 남은 과제(OIDC 전환, IRSA 최소 권한, remote state 등): [보안 설계 및 개선 과제](docs/security.md) · [비용 최적화 결정과 트레이드오프](docs/cost-optimization.md)

## 7. 테스트·검증

```bash
./gradlew build                 # 단위/슬라이스 테스트 7건 (DB·Redis 불필요)
./gradlew integrationTest       # contextLoads: MariaDB/Redis 필요 (docker compose up 후)
helm lint helm-chart/commerce-api -f helm-chart/commerce-api/values.yaml
helm template commerce helm-chart/commerce-api -f helm-chart/commerce-api/values.yaml | grep -E 'name: api-(deploy|svc|hpa)'
```

[테스트 및 검증 결과 확인 →](docs/validation.md) — 실행한 검증과 실행하지 못한 항목

## 8. 실행 방법

### Local
```bash
cp .env.example .env            # MARIADB_ROOT_PASSWORD 입력
docker compose up               # MariaDB + API (Redis 미포함 → /dbz 캐시는 동작하지 않음)
```

### AWS / EKS (유료 리소스 생성 — EKS·NAT·NLB 시간당 과금)
1. `terraform/00-module`에서 `terraform init && terraform apply`
2. namespace 생성: `commerce`, `monitoring`, `logging`, `load-test`
3. Secret 생성: `commerce-db-secret`(`mariadb-root-password`), `commerce-redis-secret`(`redis-password`), `grafana-admin-secret`(`admin-user`,`admin-password`), `alertmanager-slack-webhook`(`SLACK_WEBHOOK_URL`), `load-test-db-secret`
4. `kubectl apply -f karpenter/ -f clusterissuers/ -f argocd/apps/helm/`
5. 정리: `terraform/00-module/destroy-first.sh`(VPC_ID 수정 후)

> **저장소 이력 안내** — 공개 전에 Git 이력 전체를 정리했습니다. Terraform state·로컬 Secret 매니페스트·에디터 스왑 파일·실수로 커밋된 바이너리는 이력에서 제거하고,
> 비밀번호 값·AWS 계정 ID·OIDC ID·공인 IP·개인 이메일은 `<REDACTED>` 등 플레이스홀더로, 운영 도메인은 `commerce.example.com`으로 바꿨습니다.
> 커밋 날짜·메시지·작성자 이름·브랜치·병합 구조는 유지했고(작성자 이메일만 비공개 주소로 변경) 커밋 해시는 원본과 다릅니다.
> 문서의 커밋 해시는 이 저장소 기준으로 갱신했습니다. GitHub Actions 실행 기록과 PR 번호는 원본(비공개 보관) 기준입니다.
>
> 본인 계정으로 재현하려면 `values*.yaml`의 ECR repository, `traefik-ingressroute.yaml`·`certificate.yaml`·`values.yaml`의 도메인, ArgoCD Application의 `repoURL`을 바꿔야 합니다.

## 9. 한계와 개선 방향

- Terraform local state → S3 backend + DynamoDB/S3 lock
- CD의 장기 AWS Access Key → GitHub OIDC + 최소 권한 IAM Role
- Spot 중단 처리 완성(EventBridge → SQS, 컨트롤러 SQS 권한)
- 데이터 계층 백업(MariaDB 덤프/EBS 스냅샷)과 복구 리허설, SLO·Error Budget 정의, k6 결과 저장
- ArgoCD bootstrap(App of Apps), Secret 관리(External Secrets/SOPS) 자동화

## 디렉터리

```
.github/workflows/   CI, CD
src/                 Spring Boot API + 테스트
terraform/00-module  실제 사용 IaC (VPC, EKS, Karpenter, ArgoCD, Traefik, cert-manager)
terraform/01-no-module  모듈화 이전 초기 버전(참고용)
helm-chart/commerce-api 앱 차트(+ MariaDB 서브차트, load-test 모드)
argocd/              Application 정의와 values
karpenter/ clusterissuers/ load-test/
docs/                아키텍처·의사결정·장애·신뢰성·보안·비용·검증 문서
```

# commerce — AWS EKS 인프라 구축과 GitOps 운영 자동화

> Spring Boot API 하나를 **Terraform으로 만든 AWS EKS**에 **GitHub Actions → ECR → ArgoCD(GitOps)** 로 배포하고,
> 오토스케일링(HPA·Karpenter)·관측(Prometheus·Grafana·Loki)·HTTPS(Traefik·cert-manager)까지 구축하며 겪은 장애를 분석·기록한 개인 인프라 프로젝트입니다. 초기 구축부터 AI 코딩 도구를 활용했습니다.

- **기간**: 2026.01 ~ 2026.04 구축·운영 실습(클러스터는 종료 후 삭제). 이후 2026.08 커밋과 2026.11 코드 검토·개선·문서 정리는 실습 기간에 포함하지 않습니다
- **형태**: 개인 프로젝트 — 주차별 멘토링 과제를 바탕으로 진행. 구축 단계부터 AI 코딩 도구를 활용했고, 설계·기술 선정·구축·장애 분석·실행 검증은 본인이 수행
- **담당**: 전 범위 — Terraform(VPC/EKS/애드온), Helm 차트, CI/CD, ArgoCD, 오토스케일링, 관측, Ingress/TLS, 트러블슈팅

## 핵심 역량과 검증된 결과

- **인프라 코드화** — VPC(2AZ, Public/Private)·EKS·Karpenter·ArgoCD·Traefik·cert-manager를 Terraform 한 번에 구성 · [`terraform/00-module`](terraform/00-module)
- **배포 자동화** — push → 빌드(2026-03-03 증빙 당시 CD는 테스트 제외)·이미지 빌드 → ECR → values 태그 자동 커밋 → ArgoCD 동기화 · [Actions 성공 화면](docs/evidence.md#1-github-actions-cd-성공) · [태그 자동 커밋](docs/evidence.md#3-이미지-태그-자동-커밋)
- **관측** — 커스텀 메트릭 → ServiceMonitor → Prometheus → Grafana, Slack 알림 · [Target UP](docs/evidence.md#6-prometheus-target-up) · [Grafana](docs/evidence.md#8-grafana-경로별-요청-그래프)
- **장애 분석** — 증상 → 가설 → 근거 → 배제 → 원인 → 재검증 순서로 11건 기록(미해결 1건 포함) · [장애 사례](docs/troubleshooting.md)
- **재발 방지** — Helm 렌더링 회귀를 찾아 CI 가드 추가, 단위 테스트 7건 · [사례 9](docs/troubleshooting.md#9-메인-api-리소스가-렌더링되지-않음-helm-기본값-누락-2026-11-검토에서-발견) · [CI](.github/workflows/ci.yml)

## 대표 문제 해결 사례 — 메트릭 수집 실패, 원인 3개를 하나씩 배제

Prometheus Target이 DOWN·404였습니다. ① 클러스터에 예전 이미지가 떠 있었고(ECR 태그 ↔ Deployment 태그 비교), ② values를 고쳐도 Helm release에 **저장된 빈 태그 값**이 우선 적용됐고(`helm get values`), ③ Service·ServiceMonitor 라벨이 `app: api` / `app: commerce-api`로 섞여 있었습니다. 셋을 차례로 확인해 고친 뒤 Target UP을 확인했고, 재발을 막으려고 수동 `helm upgrade`를 그만두고 ArgoCD 렌더링으로 일원화했습니다.

[이 사례 자세히 보기 →](docs/troubleshooting.md#4-prometheus-target-down404-이미지-태그-helm-저장값-라벨-불일치-기록)

[전체 장애 원인 분석 및 해결 사례 보기 →](docs/troubleshooting.md) — ENI 기반 Pod 수 제한, 노드 등록 실패(미해결), ArgoCD Admission Hook 교착, Traefik 원본 IP 문제 등 11건

## 실제 실행 증빙 — 2026년 2~3월 구축 당시 화면

현재 운영 화면이 아니라 과거 구축 당시 캡처이며, 계정 ID와 호스트명은 가렸습니다. [전체 10장과 각 화면에서 확인한 사실 →](docs/evidence.md)

<table>
<tr>
<td width="50%"><img src="docs/evidence/images/01-github-actions-cd-success.png" alt="GitHub Actions CD 성공"><br><sub>① CD 성공: 빌드(당시 테스트 제외 `-x test`) → ECR 푸시 → 태그 커밋 (2026-03-03)</sub></td>
<td width="50%"><img src="docs/evidence/images/03-image-tag-auto-commit.png" alt="이미지 태그 자동 커밋"><br><sub>② 봇이 Helm values의 이미지 태그를 자동 커밋 (2026-03-03)</sub></td>
</tr>
<tr>
<td width="50%"><img src="docs/evidence/images/04-argocd-apps-healthy-synced.png" alt="ArgoCD Healthy Synced"><br><sub>③ ArgoCD: 앱·모니터링 스택 Healthy·Synced (2026-03-19)</sub></td>
<td width="50%"><img src="docs/evidence/images/06-prometheus-targets-up.png" alt="Prometheus Target UP"><br><sub>④ ServiceMonitor 대상 UP (2026-03-16)</sub></td>
</tr>
</table>

## 아키텍처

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

- 데이터 계층은 클러스터 내부 MariaDB(standalone)와 Redis(standalone)입니다. RDS·ElastiCache·Read Replica는 쓰지 않았습니다.
- Terraform은 로컬에서 수동으로 `apply`했습니다(local state).

1. **요청**: Client → NLB(AWS LB Controller가 Traefik Service로 생성) → Traefik `websecure` → `api-ratelimit`(평균 20 rps, burst 40) → `api-svc` → Pod.
   `/actuator/*` 는 외부 IngressRoute에서 제외되고 Prometheus는 클러스터 내부 Service로 수집합니다.
2. **캐시**: `GET /dbz` → `@Cacheable("productCount")`(Redis, TTL 60s) → 미스 시 MariaDB `count()` + `db_query_latency_seconds` 기록.
3. **배포**: `main` push → CD가 이미지 빌드·ECR push → `values.yaml`의 `api.image.tag`를 커밋 SHA로 갱신·커밋 → ArgoCD(`automated: prune, selfHeal`)가 변경 감지 후 롤아웃.

## 기술 선택 이유와 트레이드오프

| 문제 | 선택 | 고려한 대안 | 트레이드오프 |
|---|---|---|---|
| 클러스터·애드온 재현성 | Terraform + `terraform-aws-modules` | eksctl, 콘솔 수동 | 모듈 버전 업그레이드 시 파급이 큼, state 관리 필요 |
| 배포 상태 일치 | ArgoCD GitOps | Actions에서 `helm upgrade` 직접 실행 | 클러스터 자격증명을 CI에 주지 않아도 됨 ↔ 태그 커밋으로 Git 이력이 늘어남 |
| 노드 확장 | Karpenter | Cluster Autoscaler | 노드그룹 없이 인스턴스 유형 선택 ↔ IAM·SQS·서브넷 태그 등 설정 요소가 많음 |
| Ingress | Traefik(IngressRoute, Middleware) | ALB Ingress | Rate Limit·리다이렉트를 CRD로 관리 ↔ NLB 뒤 원본 IP가 보존되지 않아 IP AllowList는 되돌림 |
| 데이터 | 클러스터 내부 MariaDB/Redis | RDS, ElastiCache | 비용 절감·학습 목적 ↔ 백업/HA/페일오버 직접 책임 |

## 상세 기술 문서

| 문서 | 볼 수 있는 내용 |
|---|---|
| [인프라 구성 및 아키텍처 상세](docs/architecture.md) | 서브넷·라우팅, EKS 설정, 오토스케일링 흐름, GitOps 구성, 관측 신호 |
| [기술 선택 이유 및 대안 비교](docs/engineering-decisions.md) | Terraform·ArgoCD·Karpenter·Traefik·클러스터 내부 DB 결정과 단점 |
| [장애 원인 분석 및 해결 사례](docs/troubleshooting.md) | 11건, 근거 수준 표시 |
| [구축 당시 실행 증빙](docs/evidence.md) | 캡처 10장과 확인한 사실 |
| [안정성·장애 대응](docs/reliability.md) | SLI 현황, 장애 모드별 대응, Spot 중단 처리 공백, 런북 |
| [보안 설계 및 개선 과제](docs/security.md) · [비용 결정](docs/cost-optimization.md) | 적용한 통제, 남은 약점, 비용 트레이드오프 |
| [테스트 및 검증 결과](docs/validation.md) | 실행한 검증과 실행하지 못한 항목 |

## 구현 범위

**구현·확인한 것**
- Terraform VPC/EKS/애드온 구성과 실제 apply·destroy, GitHub Actions → ECR → ArgoCD 자동 배포
- HPA·Karpenter 오토스케일링(정성 확인), 커스텀 메트릭·ServiceMonitor·Grafana, Loki·Promtail, Alertmanager → Slack
- Traefik HTTPS 리다이렉트, Let's Encrypt 인증서, Rate Limit(429 확인)
- 2026-11 검토: Helm 렌더링 회귀 수정, HPA·selfHeal 충돌 제거, 알림 규칙 수정, 단위 테스트 7건과 CI 가드

**미구현·미검증 — 숨기지 않고 남겨 둔 과제**
- 신규 노드 등록 실패: 원인을 좁혔지만 해결을 재검증하지 못함([사례 1](docs/troubleshooting.md#1-karpenter가-만든-ec2가-node로-등록되지-않음-미해결))
- IP AllowList: NLB 뒤 원본 IP 문제로 되돌림 · Spot 중단 처리: SQS만 있고 이벤트 규칙·권한 없음
- k6 부하 테스트 수치, SLO 정의·측정, Redis 장애·Read Replica 테스트: 기록 없음
- Terraform remote state, CD의 장기 AWS 키(OIDC 전환 필요), 데이터 백업

## 다음 개선 방향

- Terraform local state → S3 backend + DynamoDB/S3 lock
- CD의 장기 AWS Access Key → GitHub OIDC + 최소 권한 IAM Role
- Spot 중단 처리 완성(EventBridge → SQS, 컨트롤러 SQS 권한)
- 데이터 계층 백업(MariaDB 덤프/EBS 스냅샷)과 복구 리허설, SLO·Error Budget 정의, k6 결과 저장
- ArgoCD bootstrap(App of Apps), Secret 관리(External Secrets/SOPS) 자동화

## 실행 방법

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

## 이력 안내

> **저장소 이력 안내** — 공개 전에 Git 이력 전체를 정리했습니다. Terraform state·로컬 Secret 매니페스트·에디터 스왑 파일·실수로 커밋된 바이너리는 이력에서 제거하고,
> 비밀번호 값·AWS 계정 ID·OIDC ID·공인 IP·개인 이메일은 `<REDACTED>` 등 플레이스홀더로, 운영 도메인은 `commerce.example.com`으로 바꿨습니다.
> 커밋 날짜·메시지·작성자 이름·브랜치·병합 구조는 유지했고(작성자 이메일만 비공개 주소로 변경) 커밋 해시는 원본과 다릅니다.
> 문서의 커밋 해시는 이 저장소 기준으로 갱신했습니다. GitHub Actions 실행 기록과 PR 번호는 원본(비공개 보관) 기준입니다.
>
> 본인 계정으로 재현하려면 `values*.yaml`의 ECR repository, `traefik-ingressroute.yaml`·`certificate.yaml`·`values.yaml`의 도메인, ArgoCD Application의 `repoURL`을 바꿔야 합니다.

- **작성자 별칭**: 커밋 작성자 `dw2`, `ej`, `euffi773`, `euneun023`은 모두 본인입니다.
- **AI 활용 구분**: 초기 구축·운영 실습(2026.01~04)에도 AI 코딩 도구를 활용했습니다. 설계·기술 선정·구축·장애 분석·실행 검증은 본인이 수행했고, 결과를 직접 실행해 확인한 기록이 커밋과 증빙입니다. 2026.08 커밋 12개는 실습 기간 이후의 별도 수정 기록입니다. 2026-11-29 커밋(`b483468`, 이후 문서 커밋)은 AI(Claude)로 코드를 검토하고 회귀 원인 확인·테스트·문서 정리를 함께 진행한 결과입니다.

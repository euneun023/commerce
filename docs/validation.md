# Validation

## 1. 이번 개선에서 실행한 검증 (로컬)

| 검증 | 명령 | 결과 |
|---|---|---|
| 변경 전 테스트 | `./gradlew test` | `contextLoads` 실패(DB 호스트 해석 불가) → CI가 `-x test`로 우회하던 원인 |
| 단위/슬라이스 테스트 | `./gradlew build` (JDK 17) | 7 tests, 0 failures |
| Helm lint | `helm lint . -f values.yaml` / `+ values.load-test.yaml` | 0 failed |
| 렌더링 비교(전) | `helm template commerce . -f values.yaml` | `api-deploy`, `api-svc`, `api-hpa` 없음 |
| 렌더링 비교(후) | 동일 | 3개 리소스 생성, Deployment `replicas` 미지정, `office-only` 미생성, `slackSendTest` 미포함 |
| load-test 렌더링 | `-f values.yaml -f values.load-test.yaml` | 변경 전후 리소스 목록 동일 |
| 스키마 | kubeconform (K8s 1.31) | 27 resources: 20 valid, 7 skipped(CRD 스키마 없음), 0 invalid |
| CD 태그 치환 | 수정한 `sed`를 values 사본에 적용 | `api.image.tag` 한 줄만 변경 |
| Terraform | `terraform fmt -check -recursive` | 3개 파일 포맷 차이(공백) — 기능 영향 없음, 미수정 |

## 2. 실행하지 못한 검증

| 항목 | 이유 |
|---|---|
| `terraform validate` / `plan` | 이 환경에서 Terraform Registry 접근 불가, AWS 자격증명 없음(유료 리소스 생성 금지) |
| `./gradlew integrationTest` | MariaDB/Redis 미기동 |
| 실제 EKS 배포·ArgoCD sync | 클러스터 접근 없음 |
| k6 부하 테스트 수치 | 과거 결과 미보관, 재실행 불가 |
| RedisDown 신규 규칙 발화 | 클러스터 필요 |

## 3. 과거 실행 근거

- GitHub Actions: 총 174회 실행. 최근 100건 중 CI 60/60 성공, CD 39/40 성공(2026-04-03 ~ 2026-08-26).
- PR #6: Prometheus target UP, `http_request_total` 조회, Grafana 시각화 확인.
- PR #9(원본, 비공개 보관): HTTPS 접속, rate limit 429 확인. IP allowlist는 허용 대상 IP까지 403이 되어 되돌림([사례 6](troubleshooting.md#6-traefik-httpsrate-limitip-allowlist-적용-기록)).
- 당시 캡처: [evidence.md](evidence.md)

# 구축 당시 실행 증빙

> **과거 구축 당시(2026년 2~3월)의 실제 화면입니다. 현재 운영 상태가 아닙니다.** 실습 종료 후 클러스터는 삭제했습니다.
> 개인 학습 기록(Notion)에 남긴 원본 캡처 가운데 Git 커밋·PR과 시기와 내용이 맞는 것만 골랐습니다.
> 공개 전에 AWS 계정 ID와 로컬 터미널 호스트명을 불투명하게 가렸고, 메타데이터를 제거하려고 이미지를 다시 저장했습니다. 화면 속 `10.10.x.x` 주소는 VPC 내부 사설 IP입니다.
> 화면에 나오는 커밋 해시는 원본 저장소 기준이라, 이 저장소의 해시를 옆에 함께 적었습니다([이력 안내](../README.md#이력-안내)).

| # | 화면 | 시기 | 확인한 사실 | 관련 기록 |
|---|---|---|---|---|
| 1 | [GitHub Actions CD 성공](#1-github-actions-cd-성공) | 2026-03-03 | `build-push-and-update` job 성공: 빌드(당시 `./gradlew build -x test`, **테스트 제외**) → ECR 로그인 → 이미지 빌드·푸시 → values 태그 갱신 → 커밋·푸시 | 커밋 `97f9a26`(원본 `34c4d37`), [CI/CD 흐름](architecture.md#4-gitops) |
| 2 | [ECR 이미지 업로드](#2-ecr-이미지-업로드) | 2026-03-03 | 커밋 SHA 7자리(`34c4d37`) 태그로 이미지 저장 | 같은 실행 |
| 3 | [이미지 태그 자동 커밋](#3-이미지-태그-자동-커밋) | 2026-03-03 | `github-actions[bot]`이 Helm values의 `image.tag`를 같은 SHA로 바꾸고 `[skip ci]`로 커밋 | [ADR-2](engineering-decisions.md#adr-2-gitopsargocd--이미지-태그-커밋) |
| 4 | [ArgoCD 애플리케이션 Healthy/Synced](#4-argocd-애플리케이션-healthysynced) | 2026-03-19 | `commerce`(Helm 차트)와 `monitoring`(kube-prometheus-stack) 둘 다 Healthy·Synced | 커밋 `bd92619`, [사례 5](troubleshooting.md#5-argocd에서-모니터링-스택-배포가-admission-hook-단계에서-멈춤-기록일부-추정) |
| 5 | [ArgoCD 리소스 트리](#5-argocd-리소스-트리) | 2026-02-24 | API Deployment·MariaDB StatefulSet·Service·PVC·Ingress가 GitOps로 관리되는 구조 | Helm 전환 이전 `k8s/` 매니페스트 단계 |
| 6 | [Prometheus Target UP](#6-prometheus-target-up) | 2026-03-16 | ServiceMonitor `commerce-api` 대상이 `/actuator/prometheus`에서 UP | PR #6(원본), [사례 4](troubleshooting.md#4-prometheus-target-down404-이미지-태그-helm-저장값-라벨-불일치-기록) |
| 7 | [커스텀 메트릭 조회](#7-커스텀-메트릭-조회) | 2026-03-16 | `http_request_total`이 path·status 라벨로 수집됨(`/healthz` 200, `/actuator/prometheus` 200, `/` 404) | [`CustomMetrics.java`](../src/main/java/com/example/commerce/global/CustomMetrics.java) |
| 8 | [Grafana 경로별 요청 그래프](#8-grafana-경로별-요청-그래프) | 2026-03-16 | `sum by (path) (http_request_total)` 시계열 | — |
| 9 | [kubectl로 동기화 상태 교차 확인](#9-kubectl로-동기화-상태-교차-확인) | 2026-03-19 | `kubectl get application -n argocd`에서도 두 앱 Synced·Healthy | 화면 4와 같은 날 |
| 10 | [Pod·ServiceMonitor 상태](#10-podservicemonitor-상태) | 2026-03 중순(기록에 날짜 없음) | API·MariaDB Pod Running, `monitoring` 네임스페이스에 ServiceMonitor 14개 생성 | 커밋 `bd92619` |

## 1. GitHub Actions CD 성공
![GitHub Actions CD 성공](evidence/images/01-github-actions-cd-success.png)

> 정정: 단계 이름은 `Run tests`이지만 당시 CD는 `./gradlew build -x test`로 **테스트를 실행하지 않았습니다**(커밋 `97f9a26`). 이 화면이 증명하는 것은 빌드·ECR 푸시·태그 커밋의 자동화이며, 테스트 통과가 아닙니다. 테스트 분리와 CI 반영은 [ADR-6](engineering-decisions.md#adr-6-테스트-계층-분리)을 참고하세요.

## 2. ECR 이미지 업로드
![ECR 이미지 업로드](evidence/images/02-ecr-image-pushed.png)

## 3. 이미지 태그 자동 커밋
AWS 계정 ID를 가렸습니다. 당시 저장소 이름은 `api-server`였고, 이후 `commerce`로 바꿨습니다.

![이미지 태그 자동 커밋](evidence/images/03-image-tag-auto-commit.png)

## 4. ArgoCD 애플리케이션 Healthy/Synced
![ArgoCD 애플리케이션](evidence/images/04-argocd-apps-healthy-synced.png)

## 5. ArgoCD 리소스 트리
![ArgoCD 리소스 트리](evidence/images/05-argocd-resource-tree.png)

## 6. Prometheus Target UP
![Prometheus Target UP](evidence/images/06-prometheus-targets-up.png)

## 7. 커스텀 메트릭 조회
이때는 `path` 라벨에 요청 URI를 그대로 넣었습니다. 2026-11 검토에서 이 방식이 라벨 수 폭증으로 이어질 수 있다고 판단해, 매칭된 라우트 패턴을 쓰도록 바꿨습니다([보안 문서](security.md)).

![커스텀 메트릭 조회](evidence/images/07-prometheus-custom-metric-query.png)

## 8. Grafana 경로별 요청 그래프
![Grafana 경로별 요청](evidence/images/08-grafana-requests-by-path.png)

## 9. kubectl로 동기화 상태 교차 확인
터미널 호스트명을 가렸습니다.

![kubectl get application](evidence/images/09-kubectl-argocd-applications.png)

## 10. Pod·ServiceMonitor 상태
![Pod와 ServiceMonitor](evidence/images/10-kubectl-pods-servicemonitors.png)

---

### 증빙이 없는 항목
k6 부하 테스트 결과 수치, SLO 측정값, Spot 중단 테스트, Redis 장애·Read Replica 테스트는 당시 기록에 **계획이나 학습 노트로만** 남아 있고 실행 결과가 없습니다. 그래서 README와 [validation.md](validation.md)에서 미구현·미검증으로 분류했습니다.

# SKUad ERP Sales

지점 발주(SO), 본사 승인·출고, 지점 도착 확인을 담당하는 독립 백엔드 서비스입니다. 프로젝트 이름은 `sales-service`, 기본 패키지는 `com.skuad.sales`입니다.

## 기술 구성

Java 17, Spring Boot 4.2.0, Gradle(Groovy), YAML, 실행 가능한 JAR를 사용합니다. 공통 의존성은 Spring Web·Security, OAuth2 Resource Server·Client, Spring Data JPA, Validation, PostgreSQL, Flyway, Actuator, Lombok입니다.

## 로컬 실행

Java 17을 설치한 뒤 프로젝트 폴더에서 실행합니다. IntelliJ에서는 Gradle JVM도 17로 선택합니다.

```bash
./gradlew bootRun
```

기본 설정은 PostgreSQL 없이 시작합니다. [상태 점검](http://localhost:8085/actuator/health)에서 `UP`을 확인합니다. 실행 포트는 `SERVER_PORT`로 변경할 수 있습니다.

## PostgreSQL 연결

PostgreSQL에 서비스용 데이터베이스를 만든 뒤 `postgres` 프로필을 사용합니다. 아래 예시는 개발 PC에서 Sales를 실행하고 User/Auth의 공개키 포트를 `18081`로 연결한 경우입니다.

```bash
SPRING_PROFILES_ACTIVE=postgres \
DB_URL=jdbc:postgresql://localhost:5432/sales_db \
DB_USERNAME=postgres \
DB_PASSWORD='<로컬 DB 비밀번호>' \
AUTH_ISSUER_URI=http://user-auth:8080 \
AUTH_JWKS_URI=http://127.0.0.1:18081/oauth2/jwks \
./gradlew bootRun
```

`AUTH_ISSUER_URI`는 User/Auth가 발급한 JWT의 `iss`와 일치해야 합니다. `AUTH_JWKS_URI`는 Sales가 실행되는 환경에서 접근할 수 있는 공개키 주소입니다. Compose 내부에서 Sales를 실행할 때는 `http://user-auth:8080/oauth2/jwks`를 사용합니다. 개발 PC의 포트가 달라지면 공개키 주소의 포트를 실제 연결 값으로 바꿉니다.

Flyway는 `postgres` 프로필로 시작할 때 스키마 마이그레이션을 적용합니다. `/actuator/health`로 기동 상태를 확인한 뒤, 로그인 응답의 액세스 토큰을 `ACCESS_TOKEN`에, 조회 권한이 있는 발주 번호를 `SO_NUMBER`에 넣어 상세 조회가 HTTP 200을 반환하는지 확인합니다.

```bash
curl --fail --show-error --silent \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  "http://127.0.0.1:8085/api/sales-orders/${SO_NUMBER}"
```

## 본사 발주 통합 검색

본사 발주 목록에서 앞뒤 공백을 제거한 1~50자 검색어는 지점명도 조회합니다. 이 검색을 사용하려면 `postgres,service-auth` 프로필을 켜고 다음 환경 변수를 설정합니다.

| 변수 | 값 |
| --- | --- |
| `INVENTORY_BASE_URL` | Sales에서 접근할 수 있는 Inventory 서비스 기본 주소 |
| `AUTH_TOKEN_URI` | Sales에서 접근할 수 있는 User/Auth의 `/internal/oauth2/token` 주소 |
| `SALES_CLIENT_ID` | `sales` |
| `SALES_CLIENT_SECRET` | 환경에서 발급받은 Sales 서비스 비밀값 |

지점명 조회에 필요한 설정이나 Inventory가 준비되지 않으면 해당 본사 검색은 `503 SO_DEPENDENCY_UNAVAILABLE`을 반환합니다. 검색어 없는 목록, 지점 목록, 발주 상세는 PostgreSQL 연결과 사용자 토큰으로 조회할 수 있습니다.

## Docker 실행과 이미지 발행

Sales 컨테이너는 내부 포트 `8080`을 사용합니다. 아래 명령으로 로컬 이미지를 빌드하고 기본 프로필의 기동을 확인할 수 있습니다.

```bash
docker build -t sales:local .
docker run --rm -e SERVER_ADDRESS=0.0.0.0 -p 127.0.0.1:18085:8080 sales:local
```

컨테이너가 실행된 뒤 다른 터미널에서 `curl --fail http://127.0.0.1:18085/actuator/health`를 호출하면 인증 없이 상태를 확인할 수 있습니다. PostgreSQL로 실행할 때는 `.env.example`을 참고해 Compose에서 연결 값을 전달합니다. 개발용 발주 시드는 `postgres,dev` 프로필로 시작할 때 적재됩니다.

PR에서는 Gradle 빌드·테스트와 Docker 이미지 빌드를 검사합니다. `main` 반영 후 CI에 성공하면 `ghcr.io/skuad-erp/sales:<커밋 SHA>`로 이미지를 발행합니다.

## 발주 출고 배포와 롤백

출고 API는 기존 `inventory_request` JSONB에 최초 Inventory 요청 본문과 결과가 미확정인 전송 목록을 저장합니다. 모든 전송이 재고 미반영으로 끝났을 때 진행 정보를 비웁니다.

출고 초안의 `R__add_shipment_retry_started.sql` 이력이 없는 DB는 기존 스키마를 사용합니다. 초안 이력이 있는 DB에서는 Sales가 기존 체크섬을 검증한 뒤 출고 완료를 막는 초안 제약만 제거합니다. 초안에서 남긴 미확정 출고는 원본 JSON 형식을 보존하므로, 초안과 호환되는 이미지도 같은 요청을 복구할 수 있습니다.

1. 모든 Sales 인스턴스를 `SALES_SHIPMENT_START_ENABLED=false`로 전환하고, 이전 설정에서 수락한 요청의 처리가 끝날 때까지 기다립니다. 이 설정에서는 새 출고를 거절하고 저장된 최초 요청의 결과 확인과 재시도를 허용합니다.
2. 미확정 출고를 결과 조회와 최초 본문 재시도로 처리합니다. `NOT_APPLIED`는 조회 시점의 결과이므로 진행 정보를 보존합니다. 결과를 확정할 수 없는 주문이 남아 있다면 복구 가능한 버전을 유지합니다.
3. 애플리케이션이 사용하는 Sales DB의 호스트·포트·DB 이름·사용자를 각각 `PGHOST`·`PGPORT`·`PGDATABASE`·`PGUSER`에 설정합니다. 아래 검사에서 종료 코드가 0일 때만 다음 배포 단계로 넘어가고, 전환이 끝날 때까지 신규 출고 중지 설정을 유지합니다. [팀 요구사항 명세서](https://app.notion.com/p/423963b593c9805d9a11e219912c8644) · [팀 API 명세서](https://app.notion.com/p/API-423963b593c980f0ae1fd714936975fd)

```bash
psql --set=ON_ERROR_STOP=1 \
  --host="${PGHOST:?Sales DB host}" --port="${PGPORT:?Sales DB port}" \
  --dbname="${PGDATABASE:?Sales DB name}" --username="${PGUSER:?Sales DB user}" <<'SQL'
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM sales_orders WHERE inventory_change_type = 'SO_SHIP') THEN
        RAISE EXCEPTION 'Unresolved Sales shipments';
    END IF;
END
$$;
SQL
```

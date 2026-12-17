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

## 발주 출고·도착 배포와 롤백

출고 API는 기존 `inventory_request` JSONB에 최초 Inventory 요청 본문과 결과가 미확정인 전송 목록을 저장합니다. 모든 전송이 재고 미반영으로 끝났을 때 진행 정보를 비웁니다.

출고 초안의 `R__add_shipment_retry_started.sql` 이력이 없는 DB는 기존 스키마를 사용합니다. 초안 이력이 있는 DB에서는 기존 체크섬과 제약을 보존합니다. 미확정 출고를 넘겨받을 때는 원본 JSON 형식을 보존하고, 재전송 전에 초안도 확인하는 재시도 표시를 주문 행 잠금 안에서 저장합니다.

### 미확정 출고를 복구할 버전으로 전환

1. Gateway 또는 프록시에서 `POST /api/sales-orders/{soNumber}/ship` 유입과 Sales에 직접 POST하는 경로를 차단합니다. 현재 버전이 이미 수락한 요청이 끝날 때까지 기다립니다.
2. 미확정 출고가 남아 있어도 현재 버전을 정지하고, 복구 가능한 버전의 모든 인스턴스를 `SALES_SHIPMENT_START_ENABLED=false`로 실행합니다. 복구 모드가 적용된 뒤 출고 경로를 열면 기존 요청만 재시도할 수 있습니다. `NOT_APPLIED`는 조회 시점의 결과이므로 진행 정보를 보존합니다.
3. 복구가 끝난 뒤 이 버전에서 신규 출고를 다시 받으려면 모든 인스턴스를 `SALES_SHIPMENT_START_ENABLED=true`로 실행합니다.

### 출고 또는 도착 복구 기능이 없는 이미지로 롤백

1. 출고와 도착을 복구할 수 있는 Sales 버전을 유지하고 미확정 `SO_SHIP`·`SO_ARRIVE`를 처리합니다. `NOT_APPLIED`는 조회 시점의 미반영 결과입니다. 이전 전송의 미반영과 실행 종료가 모두 확인될 때까지 진행 정보를 유지합니다.
2. 이미지 교체 직전에 Gateway·프록시와 Sales에 직접 접근하는 경로에서 `POST /api/sales-orders/{soNumber}/ship`과 `POST /api/sales-orders/{soNumber}/arrive` 유입을 모두 차단합니다. 신규 요청과 재시도를 모두 차단한 뒤 이미 수락한 호출이 끝날 때까지 기다립니다.
3. Sales가 사용하는 호스트·포트·DB 이름·사용자를 각각 `PGHOST`·`PGPORT`·`PGDATABASE`·`PGUSER`에 설정합니다. `SALES_DB_SCHEMA`에는 Sales JDBC 연결에서 아래 조회로 확인한 스키마 이름을 지정합니다. 팀 기본값은 `public`입니다.

   ```sql
   SELECT table_schema.nspname AS sales_db_schema
   FROM pg_catalog.pg_class AS table_info
   JOIN pg_catalog.pg_namespace AS table_schema ON table_schema.oid = table_info.relnamespace
   WHERE table_info.oid = pg_catalog.to_regclass('sales_orders');
   ```

4. 두 경로를 차단한 상태에서 이미지 교체 직전에 아래 검사를 실행합니다. 미확정 출고나 도착이 남아 있으면 복구 가능한 버전에서 처리한 후 다시 차단하고 검사합니다. 종료 코드가 0일 때만 이전 이미지로 전환합니다. 이전 이미지가 헬스 체크를 통과할 때까지 두 경로의 유입 차단을 유지하고, 이후에는 이전 이미지에서 지원하는 경로만 엽니다. 초안 마이그레이션 이력이 있는 DB에서는 아래 Flyway 설정도 적용합니다. [팀 요구사항 명세서](https://app.notion.com/p/423963b593c9805d9a11e219912c8644) · [팀 API 명세서](https://app.notion.com/p/API-423963b593c980f0ae1fd714936975fd)

```bash
psql -X --set=ON_ERROR_STOP=1 --set=sales_schema="${SALES_DB_SCHEMA:?Sales DB schema}" \
  --host="${PGHOST:?Sales DB host}" --port="${PGPORT:?Sales DB port}" \
  --dbname="${PGDATABASE:?Sales DB name}" --username="${PGUSER:?Sales DB user}" <<'SQL'
BEGIN READ ONLY;
SELECT EXISTS (
    SELECT 1
    FROM :"sales_schema".sales_orders
    WHERE inventory_change_type IN ('SO_SHIP', 'SO_ARRIVE')
) AS has_pending_stock_changes \gset
\if :has_pending_stock_changes
DO $$
BEGIN
    RAISE EXCEPTION 'Unresolved Sales shipments or arrivals';
END
$$;
\endif
COMMIT;
SQL
```

#### 초안 마이그레이션 이력이 있는 DB의 Flyway 설정

Flyway가 사용하는 스키마의 `flyway_schema_history`에 `R__add_shipment_retry_started.sql`이 성공한 적용 이력으로 남아 있다면, 해당 파일이 없는 이전 이미지의 Flyway가 시작 시 이력을 검증하도록 원본 스크립트를 제공해야 합니다. Sales 저장소 루트에서 다음 명령으로 이 파일만 담은 새 디렉터리를 준비합니다.

```bash
install -d -m 0755 ./sales-shipment-flyway
install -m 0644 src/main/resources/db/compat/shipment-draft/R__add_shipment_retry_started.sql \
  ./sales-shipment-flyway/R__add_shipment_retry_started.sql
```

준비한 디렉터리를 이전 Sales 컨테이너의 `/opt/sales-shipment-flyway`에 읽기 전용으로 연결하고, 그 위치를 기존 Flyway 경로에 추가합니다. 다음은 `postgres` 프로필에서 사용하는 Compose 설정입니다. 호스트 경로는 파일을 준비한 디렉터리의 절대 경로로 지정합니다.

```yaml
services:
  sales:
    volumes:
      - /absolute/path/sales-shipment-flyway:/opt/sales-shipment-flyway:ro
    environment:
      SPRING_FLYWAY_LOCATIONS: classpath:db/migration,filesystem:/opt/sales-shipment-flyway
```

`SPRING_FLYWAY_LOCATIONS`는 전체 경로를 덮어씁니다. 기존 프로필에 `dev`가 포함되어 있다면 `classpath:db/migration,classpath:db/demo,filesystem:/opt/sales-shipment-flyway`로 지정합니다. 적용된 파일과 체크섬이 같으면 Flyway가 이력을 검증하고 해당 SQL은 다시 실행하지 않습니다. DB의 Flyway 이력과 검증 설정을 유지한 채 이전 이미지의 `/actuator/health`가 `UP`인지 확인합니다. 초안 이력이 없는 DB는 이 항목 없이 기존 Flyway 경로로 실행합니다.

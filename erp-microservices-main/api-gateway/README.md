# api-gateway

Edge proxy that validates JWT tokens and routes requests to downstream microservices. All external traffic enters through this service.

## Responsibility

- JWT signature and expiry validation at the edge (401 before requests reach downstream)
- Reverse proxy routing to user-service, product-service, and order-service
- Passes `Authorization` header downstream for per-service re-validation

## Port

`8080`

## Technology

- Spring Boot 3.5.16, Java 21
- Spring Cloud Gateway (MVC, not WebFlux)
- Spring Security
- JJWT 0.12.6 (HMAC-SHA)
- Spring Boot Actuator
- Redis 7 + Bucket4j (login rate limiting)

## Configuration

### Environment Variables

| Variable | Default | Description |
|---|---|---|
| `JWT_SECRET` | required | Base64-encoded HMAC secret (shared with all services) |
| `REDIS_HOST` | `localhost` | Redis hostname |
| `REDIS_PORT` | `6379` | Redis port |

### `application.yml` (key settings)

```yaml
server.port: 8080
jwt.secret: ${JWT_SECRET}
spring.data.redis.host: ${REDIS_HOST:localhost}
spring.data.redis.port: ${REDIS_PORT:6379}
rate-limit.login.capacity: 5
rate-limit.login.refill-minutes: 1
```

## Routing Table

All inbound traffic hits port 8080. The gateway strips nothing from the path — it forwards the full path to the downstream service.

| Incoming Path Pattern | Forwarded To | Container |
|---|---|---|
| `/api/v1/auth/**` | port 8081 | `erp-user-service` |
| `/api/v1/users/**` | port 8081 | `erp-user-service` |
| `/api/v1/products/**` | port 8082 | `erp-product-service` |
| `/api/v1/orders/**` | port 8083 | `erp-order-service` |

## Security Model

### Public Paths (no JWT required)
```
POST /api/v1/auth/login
POST /api/v1/auth/register
POST /api/v1/auth/refresh
GET  /actuator/health
```

### All Other Paths
The `JwtAuthenticationFilter` intercepts every request not on the public list:

1. Extracts `Authorization: Bearer <token>` header.
2. Validates JWT signature (HMAC-SHA) and expiry against `JWT_SECRET`.
3. On failure: returns `401 Unauthorized` immediately — request never reaches downstream.
4. On success: sets `SecurityContextHolder`, forwards the original request (including the `Authorization` header) to the downstream service.

Downstream services independently re-validate the same JWT — the gateway is an additional defense layer, not the sole validator.

## Rate Limiting

`POST /api/v1/auth/login` is rate limited at the gateway using Redis-backed Bucket4j:

- **Limit**: 5 requests per minute per client IP
- **Exceeded**: `429 Too Many Requests` with `Retry-After: 60` header
- **Key**: client IP from `X-Forwarded-For` (or `remoteAddr` as fallback)
- **Shared state**: buckets stored in Redis — limit holds across multiple gateway instances

Filter order: `RateLimitFilter` → `JwtAuthenticationFilter` → gateway routing

## Run Commands

### With Docker Compose (recommended — starts full stack)

```bash
# From the project root
docker compose up --build api-gateway
```

### Standalone (requires other services reachable)

```bash
cd api-gateway
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments="-DJWT_SECRET=<secret>"
```

### Build JAR

```bash
cd api-gateway
./mvnw clean package -DskipTests
java -jar target/api-gateway-*.jar --jwt.secret=<secret>
```

### Build Docker image

```bash
cd api-gateway
docker build -t erp-api-gateway .
docker run -p 8080:8080 -e JWT_SECRET=<secret> erp-api-gateway
```

## Health Check

```bash
curl http://localhost:8080/actuator/health
# {"status":"UP"}
```

## Directory Structure

```
api-gateway/
├── Dockerfile
├── pom.xml
└── src/main/
    ├── java/com/erp/api_gateway/
    │   ├── ApiGatewayApplication.java
    │   ├── config/
    │   │   └── SecurityConfig.java           # Public paths, filter chain, RedisClient bean
    │   └── security/
    │       ├── JwtAuthenticationFilter.java  # Edge JWT validation
    │       ├── RateLimitFilter.java          # Redis-backed login rate limiting
    │       └── JwtService.java               # Token parsing / verification
    └── resources/
        └── application.yml                   # Routes + port + JWT + Redis + rate-limit config
```

## Key Design Decisions

- **MVC gateway, not reactive**: uses `spring-cloud-starter-gateway-server-webmvc` for a traditional servlet stack, keeping the auth filter logic simple and synchronous.
- **Rate limiting at the edge**: `RateLimitFilter` uses Redis so limits are shared across all gateway instances. Replaces the old in-memory `LoginRateLimitFilter` that was in user-service.
- **Downstream JWT re-validation**: each service holds its own `JwtAuthenticationFilter`. The gateway adds an extra layer but does not replace per-service auth — protects against direct-port bypass if network segmentation is imperfect.
- **No token rewriting**: the raw `Authorization` header is forwarded as-is; downstream services parse the same token.

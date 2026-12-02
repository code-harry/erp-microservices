# user-service

Handles user registration, authentication, and user management. The only service that issues JWTs.

## Responsibility

- User registration (assigns `CUSTOMER` role by default)
- Login with BCrypt password verification
- JWT issuance (all JWTs in the system originate here)
- User listing and retrieval (admin and self-service)
- Login rate limiting per IP (5 req/min)

## Port

`8081`

## Technology

| Technology | Purpose |
|---|---|
| Java 21, Spring Boot 3.5.15 | Runtime |
| Spring Security | Authentication & authorization |
| Spring Data JPA | Database access |
| PostgreSQL | Primary database (`userdb`) |
| Flyway | Database migrations |
| JJWT 0.12.6 (HMAC-SHA) | JWT generation & validation |
| Bucket4j | In-memory rate limiting |
| Redis | Rate limiting bucket storage |
| SpringDoc OpenAPI | Swagger UI |
| Docker | Containerization |

## Configuration

### Environment Variables

| Variable | Required | Default | Description |
|---|---|---|---|
| `DB_PASSWORD` | Yes | — | PostgreSQL password |
| `JWT_SECRET` | Yes | — | Base64-encoded HMAC signing key |
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/userdb` | JDBC URL |
| `DB_USERNAME` | No | `postgres` | Database username |
| `JWT_EXPIRATION` | No | `86400000` | Token TTL in milliseconds (24h) |
| `REDIS_HOST` | No | `localhost` | Redis hostname |
| `REDIS_PORT` | No | `6379` | Redis port |

### Profiles

| Profile | Effect |
|---|---|
| _(default)_ | `ddl-auto=validate`, Flyway enabled, SQL logging off |
| `dev` | `ddl-auto=update`, Flyway disabled, SQL logging on |

## Database

**Database**: `userdb` (PostgreSQL)

### Schema (`V1__create_users_table.sql`)

```sql
CREATE TABLE users (
    id         BIGSERIAL PRIMARY KEY,
    first_name VARCHAR(100)  NOT NULL,
    last_name  VARCHAR(100)  NOT NULL,
    email      VARCHAR(255)  NOT NULL UNIQUE,
    password   VARCHAR(255)  NOT NULL,          -- BCrypt hashed
    role       VARCHAR(50)   NOT NULL,           -- 'ADMIN' or 'CUSTOMER'
    created_at TIMESTAMP     NOT NULL,
    updated_at TIMESTAMP     NOT NULL
);
CREATE INDEX idx_users_email ON users(email);
```

### Roles

| Role | Capabilities |
|---|---|
| `CUSTOMER` | Default role on registration. Browse products, place and view own orders. |
| `ADMIN` | Full access across all services. Must be set directly in the database. |

To promote a user to ADMIN:
```bash
docker exec postgres psql -U postgres -d userdb \
  -c "UPDATE users SET role = 'ADMIN' WHERE email = 'your@email.com';"
```

## API Reference

Base URL (direct): `http://localhost:8081`  
Base URL (via gateway): `http://localhost:8080`  
Swagger UI: `http://localhost:8081/swagger-ui.html`

---

### `POST /api/v1/auth/register`

Register a new user. Assigns `CUSTOMER` role. Returns a JWT.

**Request body**
```json
{
  "firstName": "Jane",
  "lastName": "Doe",
  "email": "jane@example.com",
  "password": "secret123"
}
```

| Field | Type | Constraints |
|---|---|---|
| `firstName` | string | required, not blank |
| `lastName` | string | required, not blank |
| `email` | string | required, valid email format |
| `password` | string | required, min 8 chars, must contain ≥1 letter and ≥1 digit |

**Response `200 OK`**
```json
{
  "accessToken": "eyJhbGc...",
  "tokenType": "Bearer"
}
```

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `409` | Email already registered |

---

### `POST /api/v1/auth/login`

Authenticate and receive a JWT.

**Request body**
```json
{
  "email": "jane@example.com",
  "password": "secret123"
}
```

**Response `200 OK`**
```json
{
  "accessToken": "eyJhbGc...",
  "tokenType": "Bearer"
}
```

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `401` | Invalid credentials |
| `429` | Rate limit exceeded (5 req/min per IP); includes `Retry-After: 60` |

---

### `GET /api/v1/users`

List all users. **Requires `ADMIN` role.**

**Headers**: `Authorization: Bearer <token>`

**Response `200 OK`**
```json
[
  {
    "id": 1,
    "firstName": "Jane",
    "lastName": "Doe",
    "email": "jane@example.com",
    "role": "CUSTOMER"
  }
]
```

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |

---

### `GET /api/v1/users/{id}`

Get a user by ID. **ADMIN** can view any user; **CUSTOMER** can only view their own account.

**Headers**: `Authorization: Bearer <token>`

**Response `200 OK`**
```json
{
  "id": 1,
  "firstName": "Jane",
  "lastName": "Doe",
  "email": "jane@example.com",
  "role": "CUSTOMER"
}
```

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | CUSTOMER requesting another user |
| `404` | User not found |

---

## JWT Structure

All tokens issued by this service carry:

```json
{
  "sub": "jane@example.com",
  "role": "CUSTOMER",
  "iat": 1720000000,
  "exp": 1720086400
}
```

Signed with HMAC-SHA using the Base64-decoded `JWT_SECRET`. Expiry controlled by `JWT_EXPIRATION` (default 24h). All other services share the same secret and validate independently.

## Error Response Format

```json
{
  "status": 409,
  "message": "Email already exists: jane@example.com",
  "timestamp": "2026-07-16T10:30:00"
}
```

## HTTP Status Codes

| Status | Scenario |
|---|---|
| `200` | Success |
| `400` | Validation failure |
| `401` | Invalid credentials or missing/invalid JWT |
| `403` | Insufficient role |
| `404` | User not found |
| `409` | Email already registered |
| `429` | Login rate limit exceeded |
| `500` | Unexpected server error |

## Run Commands

### With Docker Compose (recommended)

```bash
# From the project root
docker compose up --build user-service
```

### Local — start dependencies first

```bash
docker run -d --name postgres \
  -e POSTGRES_PASSWORD=postgres \
  -e POSTGRES_DB=userdb \
  -p 5432:5432 postgres:16

docker run -d --name redis -p 6379:6379 redis:7
```

### Run (dev profile)

```bash
cd user-service
export DB_PASSWORD=postgres
export JWT_SECRET=<base64-secret>
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

### Run Tests

```bash
cd user-service
./mvnw test
```

### Build JAR

```bash
cd user-service
./mvnw clean package -DskipTests
java -jar target/user-service-*.jar \
  --spring.datasource.password=<password> \
  --jwt.secret=<secret>
```

### Build Docker Image

```bash
cd user-service
docker build -t erp-user-service .
docker run -p 8081:8081 \
  -e JWT_SECRET=<secret> \
  -e DB_PASSWORD=<password> \
  -e DB_URL=jdbc:postgresql://host:5432/userdb \
  erp-user-service
```

## Directory Structure

```
user-service/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/erp/user_service/
    │   │   ├── UserServiceApplication.java
    │   │   ├── auth/
    │   │   │   ├── AuthController.java           # POST /register, POST /login
    │   │   │   ├── AuthService.java              # Registration + login logic
    │   │   │   └── JwtService.java               # Token generation + validation
    │   │   ├── user/
    │   │   │   ├── UserController.java           # GET /users, GET /users/{id}
    │   │   │   └── UserService.java              # User retrieval
    │   │   ├── entity/
    │   │   │   ├── User.java                     # JPA entity
    │   │   │   └── Role.java                     # Enum: ADMIN, CUSTOMER
    │   │   ├── dto/
    │   │   │   ├── RegisterRequest.java
    │   │   │   ├── LoginRequest.java
    │   │   │   ├── AuthResponse.java
    │   │   │   └── UserResponse.java
    │   │   ├── repository/
    │   │   │   └── UserRepository.java
    │   │   ├── security/
    │   │   │   ├── JwtAuthenticationFilter.java  # JWT validation per request
    │   │   │   ├── LoginRateLimitFilter.java      # 5 req/min per IP on login
    │   │   │   └── CustomUserDetailsService.java
    │   │   ├── config/
    │   │   │   ├── SecurityConfig.java
    │   │   │   └── OpenApiConfig.java
    │   │   └── exception/
    │   │       ├── GlobalExceptionHandler.java
    │   │       ├── ErrorResponse.java
    │   │       ├── EmailAlreadyExistsException.java
    │   │       ├── InvalidCredentialsException.java
    │   │       └── ResourceNotFoundException.java
    │   └── resources/
    │       ├── application.properties
    │       ├── application-dev.properties
    │       └── db/migration/
    │           └── V1__create_users_table.sql
    └── test/
        └── java/com/erp/user_service/
            └── UserServiceApplicationTests.java
```

## Flyway Migrations

To add a schema change, create `V2__description.sql` in `src/main/resources/db/migration/`. Never modify existing migration files.

| File | Description |
|---|---|
| `V1__create_users_table.sql` | Creates `users` table with email index |

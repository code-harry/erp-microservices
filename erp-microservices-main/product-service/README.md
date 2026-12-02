# product-service

Manages the product catalog and stock levels. Stock adjustments are protected by a pessimistic write lock to prevent overselling under concurrent load.

## Responsibility

- Product CRUD (admin-only for mutations)
- Product listing and filtering by category with pagination
- Atomic stock adjustment (increment/decrement with pessimistic locking)
- Redis caching on product reads (TTL 10 min, evicted on writes)
- Downstream stock calls from order-service are authenticated with the same JWT

## Port

`8082`

## Technology

| Technology | Purpose |
|---|---|
| Java 21, Spring Boot 3.5.16 | Runtime |
| Spring Security | JWT-based auth, role enforcement |
| Spring Data JPA | Database access |
| PostgreSQL | Primary database (`productdb`) |
| Flyway | Database migrations |
| JJWT 0.12.6 (HMAC-SHA) | Stateless JWT validation |
| Redis 7 | Response caching (`products`, `products-page`) |
| SpringDoc OpenAPI | Swagger UI |
| Docker | Containerization |

## Configuration

### Environment Variables

| Variable | Required | Default | Description |
|---|---|---|---|
| `DB_PASSWORD` | Yes | — | PostgreSQL password |
| `JWT_SECRET` | Yes | — | Base64-encoded HMAC secret (shared with all services) |
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/productdb` | JDBC URL |
| `DB_USERNAME` | No | `postgres` | Database username |
| `REDIS_HOST` | No | `localhost` | Redis hostname |
| `REDIS_PORT` | No | `6379` | Redis port |

### Profiles

| Profile | Effect |
|---|---|
| _(default)_ | `ddl-auto=validate`, Flyway enabled, SQL logging off |
| `dev` | `ddl-auto=update`, Flyway disabled, SQL logging on |

## Database

**Database**: `productdb` (PostgreSQL)

### Schema (`V1__create_products_table.sql`)

```sql
CREATE TABLE products (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(255)    NOT NULL,
    description VARCHAR(1000),
    price       NUMERIC(19, 2)  NOT NULL,
    stock       INTEGER         NOT NULL,
    category    VARCHAR(50)     NOT NULL,
    created_at  TIMESTAMP       NOT NULL,
    updated_at  TIMESTAMP       NOT NULL
);
```

### Categories

```
ELECTRONICS | CLOTHING | FOOD | FURNITURE | OTHER
```

## API Reference

Base URL (direct): `http://localhost:8082`  
Base URL (via gateway): `http://localhost:8080`  
Swagger UI: `http://localhost:8082/swagger-ui.html`

All endpoints require `Authorization: Bearer <token>`.

---

### `GET /api/v1/products`

List all products with pagination. Optionally filter by category.

**Query Parameters**

| Parameter | Type | Required | Description |
|---|---|---|---|
| `category` | string | No | One of: `ELECTRONICS`, `CLOTHING`, `FOOD`, `FURNITURE`, `OTHER` |
| `page` | int | No | Page number, 0-based (default: 0) |
| `size` | int | No | Page size (default: 20) |
| `sort` | string | No | Sort field and direction e.g. `name,asc` (default: `name,asc`) |

**Response `200 OK`**
```json
{
  "content": [ { ... } ],
  "page": {
    "size": 20,
    "number": 0,
    "totalElements": 42,
    "totalPages": 3
  }
}
```

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |

---

### `GET /api/v1/products/{id}`

Get a single product by ID.

**Response `200 OK`** — same shape as a single item above.

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `404` | Product not found |

---

### `POST /api/v1/products`

Create a product. **Requires `ADMIN` role.**

**Request body**
```json
{
  "name": "Wireless Headphones",
  "description": "Over-ear noise cancelling",
  "price": 199.99,
  "stock": 50,
  "category": "ELECTRONICS"
}
```

| Field | Type | Constraints |
|---|---|---|
| `name` | string | required, not blank, must be unique |
| `description` | string | optional |
| `price` | decimal | required, must be > 0 |
| `stock` | integer | required, must be ≥ 0 |
| `category` | string | required, one of the Category enum values |

**Response `201 Created`** — full `ProductResponse` object.

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `409` | Product name already exists |

---

### `PUT /api/v1/products/{id}`

Full update of a product. **Requires `ADMIN` role.**

**Request body** — same shape as `POST /api/v1/products`.

**Response `200 OK`** — updated `ProductResponse`.

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Product not found |

---

### `DELETE /api/v1/products/{id}`

Delete a product. **Requires `ADMIN` role.**

**Response `204 No Content`**

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Product not found |

---

### `PATCH /api/v1/products/{id}/stock`

Adjust stock by a delta value. **Requires `ADMIN` role.** Uses a pessimistic write lock — safe under concurrent order placement.

Positive delta increases stock (restores); negative delta decreases stock (reserves).

**Request body**
```json
{
  "delta": -5
}
```

| Field | Type | Constraints |
|---|---|---|
| `delta` | integer | required; negative to deduct, positive to restore |

**Response `200 OK`** — updated `ProductResponse` with new stock level.

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Product not found |
| `500` | Insufficient stock (delta would make stock negative) |

> **Note**: This endpoint is called internally by order-service via Feign. The order-service forwards the customer's JWT — which requires the customer to be `ADMIN` for the call to succeed. Place orders only with an ADMIN JWT or service accounts.

---

## Redis Caching

Spring Cache backed by Redis. TTL is 10 minutes (`spring.cache.redis.time-to-live=600000`).

| Cache name | Populated by | Evicted by |
|---|---|---|
| `products` | `getProductById(id)` | `updateProduct`, `deleteProduct`, `adjustStock` |
| `products-page` | `getAllProducts(pageable)`, `getProductsByCategory(cat, pageable)` | `createProduct`, `updateProduct`, `deleteProduct` |

`adjustStock` only evicts the single product entry — stock changes do not affect page ordering so full page eviction is unnecessary.

Verify cache in Redis:
```bash
docker exec erp-redis redis-cli keys "*products*"
```

## Stock Locking Behaviour

The `PATCH /stock` endpoint acquires a **pessimistic write lock** (`SELECT ... FOR UPDATE`) on the product row before reading or modifying stock. This ensures that two concurrent order placements for the same product cannot both read the same stock value and both succeed when only one unit remains.

The order-service performs a pre-check via `GET /products/{id}` (no lock), then calls `PATCH /stock` (locked). There is a window between the check and the lock — the lock in `PATCH /stock` is the authoritative guard.

## Security

- **JWT validation**: stateless filter extracts email and role from the token claims. No database lookup per request.
- **ADMIN-only writes**: `POST`, `PUT`, `PATCH`, `DELETE` on `/api/v1/products/**` require `ROLE_ADMIN`.
- **Read access**: `GET /api/v1/products/**` requires any valid JWT.
- **No public endpoints** (except Swagger paths).

## Error Response Format

```json
{
  "status": 404,
  "message": "Product not found with id: 5",
  "timestamp": "2026-07-16T10:30:00"
}
```

## HTTP Status Codes

| Status | Scenario |
|---|---|
| `200` | Success (GET, PUT, PATCH) |
| `201` | Product created |
| `204` | Product deleted |
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Insufficient role |
| `404` | Product not found |
| `409` | Product name already exists |
| `500` | Stock would go negative / unexpected error |

## Run Commands

### With Docker Compose (recommended)

```bash
# From the project root
docker compose up --build product-service
```

### Local — start dependencies first

```bash
docker run -d --name postgres \
  -e POSTGRES_PASSWORD=postgres \
  -e POSTGRES_DB=productdb \
  -p 5432:5432 postgres:16
```

### Run (dev profile)

```bash
cd product-service
export DB_PASSWORD=postgres
export JWT_SECRET=<base64-secret>
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

### Run Tests

```bash
cd product-service
./mvnw test
```

### Build JAR

```bash
cd product-service
./mvnw clean package -DskipTests
java -jar target/product-service-*.jar \
  --spring.datasource.password=<password> \
  --jwt.secret=<secret>
```

### Build Docker Image

```bash
cd product-service
docker build -t erp-product-service .
docker run -p 8082:8082 \
  -e JWT_SECRET=<secret> \
  -e DB_PASSWORD=<password> \
  -e DB_URL=jdbc:postgresql://host:5432/productdb \
  erp-product-service
```

## Directory Structure

```
product-service/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/erp/product_service/
    │   │   ├── ProductServiceApplication.java
    │   │   ├── product/
    │   │   │   ├── ProductController.java        # All REST endpoints
    │   │   │   └── ProductService.java           # Business logic + stock locking
    │   │   ├── entity/
    │   │   │   ├── Product.java                  # JPA entity
    │   │   │   └── Category.java                 # Enum: ELECTRONICS, CLOTHING, ...
    │   │   ├── dto/
    │   │   │   ├── ProductRequest.java           # Create/update input
    │   │   │   ├── ProductResponse.java          # API response
    │   │   │   └── StockUpdateRequest.java       # delta field
    │   │   ├── repository/
    │   │   │   └── ProductRepository.java        # findByCategory, findByIdForUpdate
    │   │   ├── security/
    │   │   │   ├── JwtAuthenticationFilter.java  # Stateless JWT validation
    │   │   │   └── JwtService.java               # Token parsing (no DB lookup)
    │   │   ├── config/
    │   │   │   ├── SecurityConfig.java
    │   │   │   └── OpenApiConfig.java
    │   │   └── exception/
    │   │       ├── GlobalExceptionHandler.java
    │   │       ├── ErrorResponse.java
    │   │       ├── ProductAlreadyExistsException.java
    │   │       └── ResourceNotFoundException.java
    │   └── resources/
    │       ├── application.properties
    │       ├── application-dev.properties
    │       └── db/migration/
    │           └── V1__create_products_table.sql
    └── test/
        └── java/com/erp/product_service/
            ├── ProductServiceApplicationTests.java
            └── product/
                └── ProductServiceTest.java       # Full Mockito unit tests
```

## Test Coverage

`ProductServiceTest` covers all service methods with Mockito:

| Scenario | Test Cases |
|---|---|
| `getAllProducts` | empty list, multiple results |
| `getProductsByCategory` | category filter |
| `getProductById` | found, not found (404) |
| `createProduct` | success, duplicate name (409) |
| `updateProduct` | field updates, not found (404) |
| `deleteProduct` | success, not found (404) |
| `adjustStock` | decrement, increment, deplete to zero, oversell (throws), not found |

## Flyway Migrations

| File | Description |
|---|---|
| `V1__create_products_table.sql` | Creates `products` table |

To add a schema change create `V2__description.sql` — never modify existing files.

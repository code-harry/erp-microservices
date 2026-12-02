# order-service

Manages the full order lifecycle from placement to delivery. Integrates with product-service via Feign to validate stock and adjust inventory atomically when orders are placed or cancelled.

## Responsibility

- Order placement (stock pre-check + decrement via Feign)
- Order state machine: `PENDING → CONFIRMED → SHIPPED → DELIVERED`
- Order cancellation with automatic stock restoration
- Per-user order history with pagination
- Order ownership enforcement (users can only view/cancel their own orders)
- Admin order overview with status filtering and pagination

## Port

`8083`

## Technology

| Technology | Purpose |
|---|---|
| Java 21, Spring Boot 3.5.16 | Runtime |
| Spring Cloud OpenFeign | HTTP client to product-service |
| Spring Security | JWT-based auth, role enforcement |
| Spring Data JPA | Database access |
| PostgreSQL | Primary database (`orderdb`) |
| Flyway | Database migrations |
| JJWT 0.12.6 (HMAC-SHA) | Stateless JWT validation |
| SpringDoc OpenAPI | Swagger UI |
| Docker | Containerization |

## Configuration

### Environment Variables

| Variable | Required | Default | Description |
|---|---|---|---|
| `DB_PASSWORD` | Yes | — | PostgreSQL password |
| `JWT_SECRET` | Yes | — | Base64-encoded HMAC secret (shared with all services) |
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/orderdb` | JDBC URL |
| `DB_USERNAME` | No | `postgres` | Database username |
| `PRODUCT_SERVICE_URL` | No | `http://localhost:8082` | Base URL for Feign calls to product-service |

### Profiles

| Profile | Effect |
|---|---|
| _(default)_ | `ddl-auto=validate`, Flyway enabled, SQL logging off |
| `dev` | Flyway disabled, `ddl-auto=update`, SQL logging on |

## Database

**Database**: `orderdb` (PostgreSQL)

### Schema

**`V1__create_orders_table.sql`**
```sql
CREATE TABLE orders (
    id           BIGSERIAL PRIMARY KEY,
    user_email   VARCHAR(255)    NOT NULL,
    status       VARCHAR(50)     NOT NULL,
    total_amount DECIMAL(10, 2)  NOT NULL,
    created_at   TIMESTAMP       NOT NULL,
    updated_at   TIMESTAMP       NOT NULL
);

CREATE TABLE order_items (
    id           BIGSERIAL PRIMARY KEY,
    order_id     BIGINT          NOT NULL REFERENCES orders(id),
    product_id   BIGINT          NOT NULL,
    product_name VARCHAR(255)    NOT NULL,   -- snapshot at order time
    quantity     INTEGER         NOT NULL,
    unit_price   DECIMAL(10, 2)  NOT NULL    -- snapshot at order time
);
```

**`V2__widen_decimal_columns.sql`**
```sql
ALTER TABLE orders      ALTER COLUMN total_amount TYPE DECIMAL(15, 2);
ALTER TABLE order_items ALTER COLUMN unit_price   TYPE DECIMAL(15, 2);
```

> Product name and unit price are **denormalized snapshots**. Historical order records are unaffected when products are later renamed or repriced.

### Order Status

```
PENDING ──► CONFIRMED ──► SHIPPED ──► DELIVERED
   │              │
   └──────────────┴──────► CANCELLED
   (cannot cancel from SHIPPED or DELIVERED)
```

| Status | Description |
|---|---|
| `PENDING` | Order placed, awaiting admin confirmation |
| `CONFIRMED` | Admin confirmed, preparing for shipment |
| `SHIPPED` | In transit |
| `DELIVERED` | Delivered to customer |
| `CANCELLED` | Cancelled; stock restored automatically |

## API Reference

Base URL (direct): `http://localhost:8083`  
Base URL (via gateway): `http://localhost:8080`  
Swagger UI: `http://localhost:8083/swagger-ui.html`

All endpoints require `Authorization: Bearer <token>`.

---

### `POST /api/v1/orders`

Place a new order. **Requires `CUSTOMER` role.**

For each item, the service:
1. Fetches live price and stock from product-service.
2. Validates there is sufficient stock.
3. Snapshots `productName` and `unitPrice` into the order item.
4. Decrements stock via `PATCH /api/v1/products/{id}/stock` (Feign).

**Request body**
```json
{
  "items": [
    { "productId": 1, "quantity": 2 },
    { "productId": 3, "quantity": 1 }
  ]
}
```

| Field | Type | Constraints |
|---|---|---|
| `items` | array | required, at least one item |
| `items[].productId` | long | required |
| `items[].quantity` | integer | required, min 1 |

**Response `201 Created`**
```json
{
  "id": 42,
  "userEmail": "jane@example.com",
  "status": "PENDING",
  "totalAmount": 449.97,
  "items": [
    {
      "id": 101,
      "productId": 1,
      "productName": "Wireless Headphones",
      "quantity": 2,
      "unitPrice": 199.99,
      "subtotal": 399.98
    },
    {
      "id": 102,
      "productId": 3,
      "productName": "USB-C Cable",
      "quantity": 1,
      "unitPrice": 49.99,
      "subtotal": 49.99
    }
  ],
  "createdAt": "2026-07-16T10:00:00",
  "updatedAt": "2026-07-16T10:00:00"
}
```

| Status | Condition |
|---|---|
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Not a CUSTOMER |
| `404` | Product not found (product-service 404) |
| `409` | Insufficient stock for one or more items |

---

### `GET /api/v1/orders/my-orders`

Get all orders for the authenticated user (identified by JWT email) with pagination.

**Query Parameters**

| Parameter | Type | Required | Description |
|---|---|---|---|
| `page` | int | No | Page number, 0-based (default: 0) |
| `size` | int | No | Page size (default: 20) |
| `sort` | string | No | e.g. `createdAt,asc` (default: `createdAt,desc`) |

**Response `200 OK`** — `Page<OrderResponse>`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |

---

### `GET /api/v1/orders/{id}`

Get a single order by ID. **Owner or ADMIN only** — a CUSTOMER can only fetch their own orders; returns `403` otherwise.

**Response `200 OK`** — `OrderResponse`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `404` | Order not found |

---

### `GET /api/v1/orders`

List all orders. **Requires `ADMIN` role.** Optionally filter by status, with pagination.

**Query Parameters**

| Parameter | Type | Required | Description |
|---|---|---|---|
| `status` | string | No | One of: `PENDING`, `CONFIRMED`, `SHIPPED`, `DELIVERED`, `CANCELLED` |
| `page` | int | No | Page number, 0-based (default: 0) |
| `size` | int | No | Page size (default: 20) |
| `sort` | string | No | e.g. `createdAt,asc` (default: `createdAt,desc`) |

**Response `200 OK`** — `Page<OrderResponse>`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |

---

### `PATCH /api/v1/orders/{id}/confirm`

Confirm a PENDING order. **Requires `ADMIN` role.**

Transition: `PENDING → CONFIRMED`

**Response `200 OK`** — updated `OrderResponse`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Order not found |
| `409` | Order is not in `PENDING` state |

---

### `PATCH /api/v1/orders/{id}/ship`

Mark a CONFIRMED order as shipped. **Requires `ADMIN` role.**

Transition: `CONFIRMED → SHIPPED`

**Response `200 OK`** — updated `OrderResponse`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Order not found |
| `409` | Order is not in `CONFIRMED` state |

---

### `PATCH /api/v1/orders/{id}/deliver`

Mark a SHIPPED order as delivered. **Requires `ADMIN` role.**

Transition: `SHIPPED → DELIVERED`

**Response `200 OK`** — updated `OrderResponse`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `403` | Not an ADMIN |
| `404` | Order not found |
| `409` | Order is not in `SHIPPED` state |

---

### `PATCH /api/v1/orders/{id}/cancel`

Cancel an order. **Owner or ADMIN only** — a CUSTOMER can only cancel their own orders. Orders in `SHIPPED` or `DELIVERED` state cannot be cancelled.

On cancellation, stock is automatically restored via `PATCH /api/v1/products/{id}/stock` (Feign) for each order item.

**Response `200 OK`** — updated `OrderResponse` with status `CANCELLED`

| Status | Condition |
|---|---|
| `401` | Missing or invalid JWT |
| `404` | Order not found |
| `409` | Order is `SHIPPED` or `DELIVERED` (cannot cancel) |

---

## Inter-Service Communication

Order-service calls product-service using **Spring Cloud OpenFeign**.

### Feign Client: `ProductServiceClient`

Target: `${PRODUCT_SERVICE_URL}` (default `http://localhost:8082`)

| Operation | Method | Path | Purpose |
|---|---|---|---|
| Fetch product | `GET` | `/api/v1/products/{id}` | Get price and current stock |
| Adjust stock | `PATCH` | `/api/v1/products/{id}/stock` | Increment or decrement stock |

### Auth forwarding

A `RequestInterceptor` (`FeignConfig`) copies the `Authorization: Bearer <token>` header from the inbound HTTP request to every outgoing Feign call. The product-service validates the same JWT — stock adjustments therefore require the caller to be `ADMIN` (matching the product-service security rules on `PATCH /stock`).

### Order placement flow

```
Client (CUSTOMER JWT)
  │
  ▼
POST /api/v1/orders
  │
  ├── for each item:
  │     GET /api/v1/products/{id}    →  product-service (live price + stock check)
  │
  ├── validate stock for all items
  ├── save Order + OrderItems (PENDING, totalAmount computed)
  │
  └── for each item:
        PATCH /api/v1/products/{id}/stock  →  product-service (delta = -quantity)
```

### Cancel flow

```
PATCH /api/v1/orders/{id}/cancel
  │
  ├── validate status is not SHIPPED or DELIVERED
  ├── set status = CANCELLED, save
  │
  └── for each item:
        PATCH /api/v1/products/{id}/stock  →  product-service (delta = +quantity)
```

## Security

- **JWT validation**: stateless filter, no database lookup. Extracts email and role from JWT claims.
- **CUSTOMER role**: required for placing orders (`POST /api/v1/orders`).
- **ADMIN role**: required for listing all orders and all state transitions except cancel.
- **Cancel**: accessible to any authenticated user.
- Public endpoints: Swagger paths only.

## Error Response Format

```json
{
  "status": 409,
  "message": "Cannot cancel order in SHIPPED status",
  "timestamp": "2026-07-16T10:30:00"
}
```

## HTTP Status Codes

| Status | Scenario |
|---|---|
| `200` | Success |
| `201` | Order placed |
| `400` | Validation failure |
| `401` | Missing or invalid JWT |
| `403` | Insufficient role |
| `404` | Order or product not found |
| `409` | Invalid state transition or insufficient stock |
| `500` | Unexpected server error |

## Run Commands

### With Docker Compose (recommended)

```bash
# From the project root
docker compose up --build order-service
```

### Local — start dependencies first

```bash
docker run -d --name postgres \
  -e POSTGRES_PASSWORD=postgres \
  -e POSTGRES_DB=orderdb \
  -p 5432:5432 postgres:16
```

Also ensure product-service is reachable (order-service calls it via Feign).

### Run (dev profile)

```bash
cd order-service
export DB_PASSWORD=postgres
export JWT_SECRET=<base64-secret>
export PRODUCT_SERVICE_URL=http://localhost:8082
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

### Run Tests

```bash
cd order-service
./mvnw test
```

### Build JAR

```bash
cd order-service
./mvnw clean package -DskipTests
java -jar target/order-service-*.jar \
  --spring.datasource.password=<password> \
  --jwt.secret=<secret> \
  --product.service.url=http://localhost:8082
```

### Build Docker Image

```bash
cd order-service
docker build -t erp-order-service .
docker run -p 8083:8083 \
  -e JWT_SECRET=<secret> \
  -e DB_PASSWORD=<password> \
  -e DB_URL=jdbc:postgresql://host:5432/orderdb \
  -e PRODUCT_SERVICE_URL=http://erp-product-service:8082 \
  erp-order-service
```

## Directory Structure

```
order-service/
├── Dockerfile
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/erp/order_service/
    │   │   ├── OrderServiceApplication.java      # Entry point; @EnableFeignClients
    │   │   ├── order/
    │   │   │   ├── OrderController.java          # All REST endpoints
    │   │   │   └── OrderService.java             # Business logic + Feign calls
    │   │   ├── entity/
    │   │   │   ├── Order.java                    # JPA entity; OneToMany items
    │   │   │   ├── OrderItem.java                # JPA entity; price/name snapshot
    │   │   │   └── OrderStatus.java              # Enum: PENDING, CONFIRMED, ...
    │   │   ├── dto/
    │   │   │   ├── OrderRequest.java             # items list input
    │   │   │   ├── OrderItemRequest.java         # productId + quantity
    │   │   │   ├── OrderResponse.java            # full order output
    │   │   │   └── OrderItemResponse.java        # item output with subtotal
    │   │   ├── client/
    │   │   │   ├── ProductServiceClient.java     # Feign interface
    │   │   │   ├── ProductResponse.java          # Client-side DTO
    │   │   │   └── StockUpdateRequest.java       # Client-side DTO (delta)
    │   │   ├── repository/
    │   │   │   └── OrderRepository.java          # findByUserEmail, findByStatus
    │   │   ├── security/
    │   │   │   ├── JwtAuthenticationFilter.java  # Stateless JWT validation
    │   │   │   ├── JwtService.java               # Token parsing (no DB lookup)
    │   │   │   └── SecurityUtils.java            # getCallerEmail, isAdmin helpers
    │   │   ├── config/
    │   │   │   ├── FeignConfig.java              # Auth header forwarding interceptor
    │   │   │   ├── SecurityConfig.java
    │   │   │   └── OpenApiConfig.java
    │   │   └── exception/
    │   │       ├── GlobalExceptionHandler.java
    │   │       ├── ErrorResponse.java
    │   │       ├── InvalidOrderStateException.java
    │   │       └── ResourceNotFoundException.java
    │   └── resources/
    │       ├── application.properties
    │       ├── application-dev.properties
    │       └── db/migration/
    │           ├── V1__create_orders_table.sql
    │           └── V2__widen_decimal_columns.sql
    └── test/
        └── java/com/erp/order_service/
            ├── OrderServiceApplicationTests.java
            └── order/
                └── OrderServiceTest.java         # Full Mockito unit tests
```

## Test Coverage

`OrderServiceTest` covers all service methods with Mockito:

| Scenario | Test Cases |
|---|---|
| `placeOrder` | saves order + decrements stock, multiple items, insufficient stock (409) |
| `getOrderById` | found, not found (404) |
| `confirmOrder` | PENDING→CONFIRMED (valid), SHIPPED→CONFIRMED (invalid 409) |
| `shipOrder` | CONFIRMED→SHIPPED (valid) |
| `deliverOrder` | SHIPPED→DELIVERED (valid) |
| `cancelOrder` | from PENDING (cancels + restores stock), from CONFIRMED (same), from SHIPPED (throws), from DELIVERED (throws) |
| `getOrdersByUser` | returns user's orders |
| `getOrdersByStatus` | status filter |
| `getAllOrders` | returns all |

## Flyway Migrations

| File | Description |
|---|---|
| `V1__create_orders_table.sql` | Creates `orders` and `order_items` tables |
| `V2__widen_decimal_columns.sql` | Widens decimal columns to `DECIMAL(15,2)` |

To add a schema change create the next versioned file — never modify existing migrations.

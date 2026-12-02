# ERP Microservices Platform

A Spring Boot microservices ERP system with JWT-based authentication, product catalog management, and order lifecycle tracking.

## Architecture Overview

```
                        ┌─────────────────────────────┐
                        │         api-gateway          │
                        │         :8080                │
                        │  JWT validation at edge      │
                        └──────┬────────┬────────┬────┘
                               │        │        │
              ┌────────────────┘        │        └────────────────┐
              ▼                         ▼                         ▼
   ┌──────────────────┐    ┌──────────────────┐    ┌──────────────────┐
   │   user-service   │    │  product-service  │    │  order-service   │
   │     :8081        │    │     :8082         │    │     :8083        │
   │  Auth + Users    │    │  Catalog + Stock  │◄───│  Order Lifecycle │
   └────────┬─────────┘    └────────┬──────────┘    └────────┬─────────┘
            │                       │                         │
            ▼                       ▼                         │
   ┌──────────────────┐    ┌──────────────────┐               │
   │  userdb          │    │  productdb        │               │
   │  (PostgreSQL)    │    │  (PostgreSQL)     │               │
   └──────────────────┘    └──────────────────┘               ▼
                                                    ┌──────────────────┐
   ┌───────────────────────────────────────────────┐│  orderdb         │
   │  Redis :6379  (user-service: rate limiting)   ││  (PostgreSQL)    │
   └───────────────────────────────────────────────┘└──────────────────┘
```

## Services

| Service | Port | Responsibility |
|---|---|---|
| [api-gateway](./api-gateway/README.md) | 8080 | JWT edge validation, reverse proxy routing |
| [user-service](./user-service/README.md) | 8081 | Registration, login, user management |
| [product-service](./product-service/README.md) | 8082 | Product catalog, stock management |
| [order-service](./order-service/README.md) | 8083 | Order lifecycle, stock integration |

## Technology Stack

- **Runtime**: Java 21, Spring Boot 3.5.x
- **API Gateway**: Spring Cloud Gateway (MVC)
- **Auth**: JJWT 0.12.6 (HMAC-SHA), Spring Security
- **Database**: PostgreSQL 16 (three separate databases)
- **Migrations**: Flyway
- **Caching/Rate Limiting**: Redis 7 (user-service)
- **Inter-Service Calls**: Spring Cloud OpenFeign (order → product)
- **API Docs**: SpringDoc OpenAPI / Swagger UI
- **Containers**: Docker + Docker Compose

## Quick Start

### Prerequisites

- Docker and Docker Compose installed
- Ports 8080–8083, 5433, 6379 available

### 1. Configure environment

```bash
cp .env.example .env   # or create .env manually
```

`.env` requires:
```env
DB_PASSWORD=your_db_password
JWT_SECRET=base64_encoded_hmac_secret   # min 32 bytes before encoding
```

Generate a secure JWT secret:
```bash
openssl rand -base64 32
```

### 2. Start all services

```bash
docker compose up --build
```

### 3. Verify

```bash
curl http://localhost:8080/actuator/health
```

All services expose Swagger UI:
- Gateway health: `http://localhost:8080/actuator/health`
- User service: `http://localhost:8081/swagger-ui.html`
- Product service: `http://localhost:8082/swagger-ui.html`
- Order service: `http://localhost:8083/swagger-ui.html`

## API Overview (via Gateway — port 8080)

All requests go through the gateway at `http://localhost:8080`.

### Auth (public)
```
POST /api/v1/auth/register
POST /api/v1/auth/login
```

### Users (JWT required)
```
GET  /api/v1/users          # ADMIN only
GET  /api/v1/users/{id}     # ADMIN or account owner
```

### Products (JWT required)
```
GET    /api/v1/products               # any authenticated user
GET    /api/v1/products/{id}          # any authenticated user
POST   /api/v1/products               # ADMIN only
PUT    /api/v1/products/{id}          # ADMIN only
DELETE /api/v1/products/{id}          # ADMIN only
PATCH  /api/v1/products/{id}/stock    # ADMIN only
```

### Orders (JWT required)
 

Token expiry: 24 hours (configurable via `JWT_EXPIRATION` in user-service).

## Database Structure

One PostgreSQL instance hosts three databases, initialized by `init-db.sql`:

| Database | Owner Service | Key Tables |
|---|---|---|
| `userdb` | user-service | `users` |
| `productdb` | product-service | `products` |
| `orderdb` | order-service | `orders`, `order_items` |

## Typical Workflow

```
1. Register        POST /api/v1/auth/register   → receive JWT
2. Login           POST /api/v1/auth/login       → receive JWT
3. Browse products GET  /api/v1/products          → list catalog
4. Place order     POST /api/v1/orders            → stock reserved
5. Admin confirms  PATCH /api/v1/orders/{id}/confirm
6. Admin ships     PATCH /api/v1/orders/{id}/ship
7. Admin delivers  PATCH /api/v1/orders/{id}/deliver
```

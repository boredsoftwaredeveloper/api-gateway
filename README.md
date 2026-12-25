# API Gateway

Spring Cloud Gateway service — single entry point for all client traffic.

## What it does
- **Sign-in (backend-for-frontend):** the gateway is the OAuth2 client of the auth service. The browser only ever holds an `HttpOnly` `__Host-SESSION` cookie; access and refresh tokens stay in the server-side session (Redis, shared by all instances) and are attached to proxied calls (`TokenRelay`)
- **Routing:** Static routes to backend services via env vars (`PROFILE_SERVICE_URL`, `REGRET_STREAM_URL`)
- **CORS:** Allows `boredsoftwaredeveloper.xyz` and `localhost:4200`
- **Circuit Breaking:** Resilience4j per route with fallback responses
- **Request Logging:** Method, path, status, latency on every request
- **Error Handling:** Structured JSON error responses

## Run locally
```bash
./gradlew bootRun
# Gateway on http://localhost:8080
# Expects Profile Service on http://localhost:8081
# Expects Regret Stream on http://localhost:8082
```

## Sign-in endpoints
| Endpoint | Purpose |
|----------|---------|
| `GET /oauth2/authorization/bored` | Browser navigation that starts sign-in (authorization code + PKCE + client secret) |
| `GET /login/oauth2/code/bored` | Callback registered at the auth service; always ends on `FRONTEND_URL` (`/login?error=sso` on failure) |
| `GET /session` | `200 application/jwt` with the signed ID token (the app decodes it for display), `204` when signed out |
| `GET /csrf` | `{headerName, parameterName, token}`; also sets the `__Host-XSRF-TOKEN` cookie. Send the token back on `POST`/`PUT`/`DELETE` |
| `POST /logout` | Revokes the refresh token, ends the session and the auth-service session, then redirects to `FRONTEND_URL` |

Anything a caller sends in `Authorization` / `X-Forwarded-Authorization` is dropped; only the session's token is relayed. Writes also need an allowed `Origin`. Everything not listed (apart from `GET /api/**`, health and info) is denied.

## Environment variables
| Variable | Default | Description |
|----------|---------|-------------|
| `SERVER_PORT` | `8080` | Gateway listen port |
| `PROFILE_SERVICE_URL` | `http://localhost:8081` | Profile Service Cloud Run URL |
| `REGRET_STREAM_URL` | `http://localhost:8082` | Regret Stream Service Cloud Run URL |
| `AUTH_ISSUER` | `http://localhost:9000` | Public URL of the auth service |
| `BORED_WEB_CLIENT_ID` | `bored-web` | Registered client id |
| `BORED_WEB_CLIENT_SECRET` | `local-dev-secret` | Client secret (Secret Manager in production) |
| `FRONTEND_URL` | `http://localhost:4200` | The only place the browser is redirected to after sign-in or logout |
| `GATEWAY_BASE_URL` | `http://localhost:8080` | Public URL of this gateway; the redirect URI is `<this>/login/oauth2/code/bored` |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_SSL_ENABLED` | unset | Shared web-session store; unset means in-memory sessions (local runs) |
| `SPRINGDOC_ENABLED` | `true` | Swagger UI and API docs; `false` in production |

## Build & test
```bash
./gradlew clean check    # compile + test + coverage verification
./gradlew bootJar        # build executable JAR
```

## Docker
```bash
docker build -t api-gateway .
docker run -p 8080:8080 \
  -e PROFILE_SERVICE_URL=http://host.docker.internal:8081 \
  -e REGRET_STREAM_URL=http://host.docker.internal:8082 \
  api-gateway
```

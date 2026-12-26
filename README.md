# API Gateway

Spring Cloud Gateway service — single entry point for all client traffic.

## What it does
- **Sign-in (backend-for-frontend):** the gateway is the OAuth2 client of the auth service. The browser only ever holds an `HttpOnly` `__Host-SESSION` cookie; access and refresh tokens stay in the server-side session (Redis, shared by all instances) and are attached to proxied calls (`TokenRelay`)
- **Routing:** Static routes to backend services via env vars (`PROFILE_SERVICE_URL`, `REGRET_STREAM_URL`, `LABS_SERVICE_URL`)
- **CORS:** Allows `boredsoftwaredeveloper.xyz` and `localhost:4200`
- **Circuit Breaking:** Resilience4j per route with fallback responses
- **Request Logging:** Method, path, status, latency on every request
- **Error Handling:** Structured JSON error responses
- **Warm-up:** one Cloud Scheduler job calls `GET /warmup`; the gateway then calls `/actuator/health` on every service, so none of them is cold when a visitor arrives

## Run locally
```bash
./gradlew bootRun
# Gateway on http://localhost:8080
# Expects Profile Service on http://localhost:8081
# Expects Regret Stream on http://localhost:8082
# Expects Labs Service on http://localhost:8084
```

## Routes
| Path | Who may call it | Goes to |
|------|-----------------|---------|
| `/api/v1/profiles/**`, `/api/v1/experiences/**`, `/api/v1/achievements/**`, `/api/v1/aspirations/**` | `GET` anyone; `POST`, `PUT`, `DELETE` signed in | Profile Service (`PROFILE_SERVICE_URL`) |
| `/api/v1/feed/**` | `GET` anyone; `POST`, `PUT`, `DELETE` signed in | Regret Stream (`REGRET_STREAM_URL`) |
| `/api/v1/expenses/**` (Hisab Barabar) | `GET`, `POST`, `PUT`, `DELETE`, all signed in: reads are private too | Labs Service (`LABS_SERVICE_URL`) |
| `POST /api/v1/expenses/guest/**` (the anonymous calculators) | anyone, with the CSRF token and an allowed `Origin`; no session is needed | Labs Service |

Public reads load no session and relay no token; every other proxied call relays the session's access token (`TokenRelay`), except the guest calls: they never carry a token, even when a session exists. The guest calls are limited per caller address (an IPv6 caller by its /64) and, in total, per gateway instance (variables below). Over a limit the answer is `429` with `Retry-After` and a JSON error body (`status`, `error`, `message`, `timestamp`, `path`). Each instance counts for itself, so with two instances the real ceiling is twice the setting. When a circuit breaker trips, every method gets the `503` JSON fallback. Labs has a breaker and a 50 s time limit of its own, since it takes about 23 s to start from cold.

## Sign-in endpoints
| Endpoint | Purpose |
|----------|---------|
| `GET /oauth2/authorization/bored` | Browser navigation that starts sign-in (authorization code + PKCE + client secret) |
| `GET /login/oauth2/code/bored` | Callback registered at the auth service; always ends on `FRONTEND_URL` (`/login?error=sso` on failure) |
| `GET /session` | `200 application/jwt` with the signed ID token (the app decodes it for display), `204` when signed out |
| `GET /csrf` | `{headerName, parameterName, token}`; also sets the `__Host-XSRF-TOKEN` cookie. Send the token back on `POST`/`PUT`/`DELETE` |
| `POST /logout` | Revokes the refresh token, ends the session and the auth-service session, then redirects to `FRONTEND_URL` |

Anything a caller sends in `Authorization` / `X-Forwarded-Authorization` is dropped; only the session's token is relayed. The browser's `Cookie` header (the session id) is not forwarded to the services either. Writes also need an allowed `Origin`. Everything not listed (apart from `GET /api/**` other than `/api/v1/expenses/**`, `GET /warmup`, health and info) is denied.

## Warm-up
One Cloud Scheduler job (`warm-all`, every 10 minutes) calls `GET /warmup`. The gateway then calls `GET <url>/actuator/health` on every service in `bored.warmup.targets` (`application.yml`, built from the same `PROFILE_SERVICE_URL`, `REGRET_STREAM_URL`, `LABS_SERVICE_URL` and `AUTH_ISSUER` variables as the routes), all at once, so a service that scaled to zero starts before a visitor needs it. A service on Cloud Run gets the gateway's Google ID token, plus an empty `X-Forwarded-Authorization` as on proxied calls. The gateway answers an empty `204` only after every service has answered or `bored.warmup.timeout` (45 s) has passed, because Cloud Run takes the CPU away once the response is sent. A service that is down or slow is logged and never stops the others. The endpoint is public and returns nothing.

To keep a new service awake, add its base URL to `bored.warmup.targets`; the job does not change.

```bash
gcloud scheduler jobs create http warm-all --location=us-central1 --schedule="*/10 * * * *" \
  --http-method=GET --uri=https://<gateway>.run.app/warmup --attempt-deadline=60s
```

## Environment variables
| Variable | Default | Description |
|----------|---------|-------------|
| `SERVER_PORT` | `8080` | Gateway listen port |
| `PROFILE_SERVICE_URL` | `http://localhost:8081` | Profile Service Cloud Run URL |
| `REGRET_STREAM_URL` | `http://localhost:8082` | Regret Stream Service Cloud Run URL |
| `LABS_SERVICE_URL` | `http://localhost:8084` | Labs Service (Hisab Barabar) Cloud Run URL |
| `GUEST_RATE_LIMIT_PER_MINUTE` | `120` | Guest calculator calls per caller address per minute (at least 1) |
| `GUEST_RATE_LIMIT_GLOBAL_PER_MINUTE` | `600` | Guest calculator calls per minute from all callers together, per gateway instance (at least 1) |
| `AUTH_ISSUER` | `http://localhost:9000` | Public URL of the auth service |
| `BORED_WEB_CLIENT_ID` | `bored-web` | Registered client id |
| `BORED_WEB_CLIENT_SECRET` | `local-dev-secret` | Client secret (Secret Manager in production) |
| `FRONTEND_URL` | `http://localhost:4200` | The only place the browser is redirected to after sign-in or logout |
| `GATEWAY_BASE_URL` | `http://localhost:8080` | Public URL of this gateway; the redirect URI is `<this>/login/oauth2/code/bored` |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_SSL_ENABLED` | unset | Shared web-session store; unset means in-memory sessions (local runs). The public `/actuator/health` does not check it: anyone can call it, and each check would spend an Upstash command |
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
  -e LABS_SERVICE_URL=http://host.docker.internal:8084 \
  api-gateway
```

# nginx Reverse Proxy for MegaRepo (Recommended for Production)

This guide sets up nginx as a TLS-terminating reverse proxy in front of MegaRepo.
This is the recommended production setup because:

- Let's Encrypt integration is seamless with certbot
- nginx handles TLS termination efficiently
- No need to convert certificates to Java keystores
- Battle-tested configuration for Docker registry proxying

## nginx Configuration

Save as `/etc/nginx/sites-available/megarepo` (or use the docker-compose setup below):

```nginx
upstream megarepo {
    server 127.0.0.1:8080;
    keepalive 32;
}

server {
    listen 80;
    server_name megarepo.example.com;

    # Redirect all HTTP to HTTPS
    location / {
        return 301 https://$host$request_uri;
    }

    # Let's Encrypt challenge
    location /.well-known/acme-challenge/ {
        root /var/www/certbot;
    }
}

server {
    listen 443 ssl;
    http2 on;
    server_name megarepo.example.com;

    # TLS certificates (Let's Encrypt)
    ssl_certificate     /etc/letsencrypt/live/megarepo.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/megarepo.example.com/privkey.pem;

    # Modern TLS configuration
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_ciphers ECDHE-ECDSA-AES128-GCM-SHA256:ECDHE-RSA-AES128-GCM-SHA256:ECDHE-ECDSA-AES256-GCM-SHA384:ECDHE-RSA-AES256-GCM-SHA384;
    ssl_prefer_server_ciphers off;
    ssl_session_cache shared:SSL:10m;
    ssl_session_timeout 1d;
    ssl_session_tickets off;

    # HSTS
    add_header Strict-Transport-Security "max-age=63072000" always;

    # Docker requires no upload size limit for large image layers
    client_max_body_size 0;

    # Required for Docker chunked uploads
    chunked_transfer_encoding on;

    # Addresses in answers stay as they are. nginx would add its own port to them, which is
    # another one than clients use if it is published as "8443:443"
    absolute_redirect off;

    location / {
        proxy_pass http://megarepo;

        # With the port, if clients use another one than 443
        proxy_set_header Host              $http_host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        # Large image pushes can take a long time
        proxy_read_timeout    900;
        proxy_send_timeout    900;
        proxy_connect_timeout 60;

        # Required for streaming Docker blob uploads
        proxy_request_buffering off;
        proxy_buffering         off;

        # WebSocket support (optional, for future live UI updates)
        proxy_http_version 1.1;
        proxy_set_header   Upgrade    $http_upgrade;
        proxy_set_header   Connection $connection_upgrade;
    }
}

# WebSocket upgrade map
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
```

MegaRepo believes the `X-Forwarded-*` headers of an nginx on the same machine or in the same
Compose file. If nginx runs on another server, add its address to
`megarepo.network.trusted-proxies` or under *System → HTTP*, see
[Behind a Reverse Proxy](admin-guide.md#behind-a-reverse-proxy).

## Docker Compose (Full Stack with nginx + certbot)

Save as `docker-compose.prod.yml`:

```yaml
services:
  megarepo:
    image: bsnsoft/megarepo:0.12.0
    restart: unless-stopped
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/megarepo?stringtype=unspecified
      SPRING_DATASOURCE_USERNAME: megarepo
      SPRING_DATASOURCE_PASSWORD: ${DB_PASSWORD}
    volumes:
      - megarepo-data:/opt/megarepo/data
    depends_on:
      db:
        condition: service_healthy
    networks:
      - internal

  db:
    image: postgres:16-alpine
    restart: unless-stopped
    environment:
      POSTGRES_DB: megarepo
      POSTGRES_USER: megarepo
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes:
      - postgres-data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U megarepo"]
      interval: 5s
      timeout: 5s
      retries: 5
    networks:
      - internal

  nginx:
    image: nginx:1.27-alpine
    restart: unless-stopped
    ports:
      - "80:80"
      - "443:443"
    volumes:
      - ./nginx.conf:/etc/nginx/conf.d/default.conf:ro
      - certbot-etc:/etc/letsencrypt:ro
      - certbot-var:/var/www/certbot:ro
    depends_on:
      - megarepo
    networks:
      - internal

  certbot:
    image: certbot/certbot
    volumes:
      - certbot-etc:/etc/letsencrypt
      - certbot-var:/var/www/certbot
    # Renews twice a day if necessary. See "Initial Setup" for the first certificate.
    entrypoint: "/bin/sh -c 'trap exit TERM; while :; do certbot renew --quiet; sleep 12h & wait $${!}; done'"

volumes:
  megarepo-data:
  postgres-data:
  certbot-etc:
  certbot-var:

networks:
  internal:
```

Without Docker Compose, publish the port of MegaRepo on `127.0.0.1` only, for example
`-p 127.0.0.1:8080:8080`. Otherwise it can be reached past nginx, without TLS.

When using docker-compose, change the nginx upstream to:

```nginx
upstream megarepo {
    server megarepo:8080;
    keepalive 32;
}
```

## Initial Setup

### 1. Create environment file

```bash
cat > .env <<EOF
DB_PASSWORD=$(openssl rand -base64 32)
EOF
```

### 2. Obtain initial Let's Encrypt certificate

nginx does not start while the certificate is missing. For this step, leave only the `server` block
for port 80 in `nginx.conf` and set the one for port 443 aside.

```bash
docker compose -f docker-compose.prod.yml up -d nginx

# --entrypoint, because the service runs a loop for renewals instead of certbot itself
docker compose -f docker-compose.prod.yml run --rm --entrypoint certbot certbot \
  certonly --webroot --webroot-path=/var/www/certbot \
  --email admin@example.com --agree-tos --no-eff-email \
  -d megarepo.example.com
```

Put the `server` block for port 443 back and restart everything:

```bash
docker compose -f docker-compose.prod.yml down
docker compose -f docker-compose.prod.yml up -d --wait

# Initial password of "admin"
docker compose -f docker-compose.prod.yml exec megarepo cat /opt/megarepo/data/admin.password
```

### 3. Set up automatic certificate renewal

The service `certbot` renews the certificate by itself. nginx has to read it again, for example
every morning. Replace `/opt/megarepo` by the directory of the Compose file:

```bash
echo "0 5 * * * root cd /opt/megarepo && docker compose -f docker-compose.prod.yml exec -T nginx nginx -s reload" \
  | sudo tee /etc/cron.d/megarepo-certbot
```

## More Than One Docker Repository

Docker clients always ask for `/v2/` at the root of a host, and there MegaRepo answers with one
repository, `megarepo.docker.default-repository`. To reach another one, such as `team-images`, give it a
host name of its own and pass `/v2/` there on to `/repository/team-images/v2/`. The login is at
`/repository/team-images/` and goes to MegaRepo as it is.

```nginx
server {
    listen 443 ssl;
    http2 on;
    server_name team-images.example.com;

    ssl_certificate     /etc/letsencrypt/live/team-images.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/team-images.example.com/privkey.pem;

    client_max_body_size 0;
    absolute_redirect    off;

    proxy_set_header Host              $http_host;
    proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;

    proxy_http_version      1.1;
    proxy_set_header        Connection "";
    proxy_read_timeout      900;
    proxy_send_timeout      900;
    proxy_request_buffering off;
    proxy_buffering         off;

    location /v2/ {
        proxy_pass http://megarepo/repository/team-images/v2/;

        # Uploads have to continue below /v2/. With the older of its two image stores (overlay2),
        # Docker sends no login to any other address, and "docker push" fails with "unauthorized".
        proxy_redirect /repository/team-images/v2/ /v2/;
    }

    location /repository/team-images/ {
        proxy_pass http://megarepo;
    }
}
```

Images are then called `team-images.example.com/app:1.0`.

## Docker Daemon Configuration

With a valid Let's Encrypt certificate, no special Docker daemon configuration
is needed. Docker will trust the certificate automatically.

For custom domains or internal CAs, see [tls-setup.md](tls-setup.md) for
Docker daemon trust configuration.

## Verifying the Setup

```bash
# Test HTTPS
curl https://megarepo.example.com/api/v1/status

# Test Docker with an image of your own
docker login megarepo.example.com
docker pull alpine
docker tag alpine megarepo.example.com/alpine:test
docker push megarepo.example.com/alpine:test
```

The address leads to the repository `docker-hosted`. To pull images of Docker Hub through it as
well, see [One address for all images](admin-guide.md#one-address-for-all-images).

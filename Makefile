.PHONY: env infra-up up down reset test-java test-java-all test-web build-web test-e2e

env: .env

.env:
	@umask 077 && sed -e "s/^JWT_SECRET=$$/JWT_SECRET=$$(openssl rand -hex 32)/" \
		-e "s/^WEBHOOK_HMAC_SECRET=$$/WEBHOOK_HMAC_SECRET=$$(openssl rand -hex 32)/" .env.example > .env
	@echo "Created .env with new secrets"

infra-up:
	docker compose up -d --wait postgres

up: .env
	docker compose up --build

down:
	docker compose down

# Deletes the database with every invoice and the ledger
reset:
	docker compose down -v

test-java:
	docker run --rm -v $(PWD)/apps/api:/src -v rentledger_m2:/root/.m2 -w /src maven:3.9.9-eclipse-temurin-21-alpine mvn -B test

# In a database of its own: the tests leave accounts with known passwords and ledger entries that cannot be deleted
test-java-all: infra-up
	@docker compose exec -T postgres createdb -U rentledger rentledger_test 2>/dev/null || true
	docker run --rm --network host -v $(PWD)/apps/api:/src -v rentledger_m2:/root/.m2 -w /src \
		-e SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:5436/rentledger_test" \
		-e SPRING_DATASOURCE_USERNAME="rentledger" \
		-e SPRING_DATASOURCE_PASSWORD="rentledger_dev" \
		maven:3.9.9-eclipse-temurin-21-alpine mvn -B verify

test-web:
	cd apps/web && npm test

build-web:
	cd apps/web && npm run build

test-e2e:
	cd apps/web && E2E_API_URL="http://localhost:8081" E2E_WEB_URL="http://localhost:5174" npm run test:e2e

.PHONY: infra-up infra-down up down test-java test-java-all test-web build-web test-e2e

infra-up:
	docker compose up -d --wait postgres redis

infra-down:
	docker compose down -v

up:
	docker compose up --build

down:
	docker compose down -v

test-java:
	docker run --rm -v $(PWD)/apps/api:/src -v rentledger_m2:/root/.m2 -w /src maven:3.9.9-eclipse-temurin-21-alpine mvn -B test

test-java-all: infra-up
	docker run --rm --network host -v $(PWD)/apps/api:/src -v rentledger_m2:/root/.m2 -w /src \
		-e SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:5436/rentledger" \
		-e SPRING_DATASOURCE_USERNAME="rentledger" \
		-e SPRING_DATASOURCE_PASSWORD="rentledger_dev" \
		-e RENTLEDGER_WEBHOOK_SECRET="rentledger-dev-webhook-secret" \
		-e RENTLEDGER_JWT_SECRET="rentledger-dev-jwt-secret-change-me" \
		-e RENTLEDGER_AUTO_SEED="true" \
		maven:3.9.9-eclipse-temurin-21-alpine mvn -B verify

test-web:
	cd apps/web && npm test

build-web:
	cd apps/web && npm run build

test-e2e:
	cd apps/web && E2E_API_URL="http://localhost:8081" E2E_WEB_URL="http://localhost:5174" npm run test:e2e

# Branch coverage

Generate the Java reports after the normal integration tests:

```sh
./mvnw -Pcoverage verify
```

Each module writes HTML and XML coverage under `target/site/jacoco/`.
CI uploads these reports as the `java-branch-coverage` artifact.

For the Node web server and browser test harness, build the dashboard and
install Playwright Chromium, then run:

```sh
cd web
npm ci
npm run build:dashboard
npx --no-install playwright-core install chromium
npm run test:coverage
```

The Node coverage table lists the production server scripts and browser test
fixtures individually. Angular component code runs in Chromium and its
branch coverage requires separate browser instrumentation.

The goal is 100% branch coverage. Use the measured per-module and per-file
results when deciding which cases still need tests.

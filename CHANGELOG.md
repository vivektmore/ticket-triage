# Changelog

All notable changes to this project are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Email the owner when the app fails (#42)
- Kill switch, CodeQL, SBOM and security policy (#41)

### Changed

- Rename references to tickettriage-springai (#29)

### Fixed

- Check the database in /health and add /live (#40)

### Documentation

- Add jump links under the README video
- Order README sections by build lifecycle (#45)
- Merge the two production sections into one (#44)
- Show code scanning, SBOM, security policy and kill switch in the readiness table (#43)
- Add production readiness table and operations guide (#38)
- Add Upwork link to the hire section (#39)
- Narrow the README GIF to 720 px so it loads faster (#37)
- Link the walkthrough video (#35)
- Compress the README GIF so the page loads faster (#32)

### Build and CI

- Start the full app with the README quick start (#31)

### Maintenance

- Name the image and Azure resources after the repository (#30)

## [1.0.0] - 2026-12-19

### Added

- Add Logback PII masking with tests, .gitattributes, and loopback compose bindings (#22)
- Deploy to Azure Container Apps with Terraform (#20)
- Add triage domain rules, Spring AI clients, API, and Agent Queue UI

### Changed

- Move the model call out of the DB transaction, fail fast on config, honest evals and CI checks (#13)

### Fixed

- Mask API key fields and rename the general question preset (#27)
- Refuse sample keys in production whatever the provider; add budget alerts (#24)
- Upgrade to Spring Boot 4.2 and Spring AI 2.1 (#19)
- Upgrade Spring Boot and libraries with known vulnerabilities (#17)

### Documentation

- Add recording and live eval results for both ticket sets (#28)
- Name the product Swanvik Ticket Triage (#26)
- Add Production & Engineering Standards and team customization sections (#23)
- Add README with live eval metrics, CLAUDE.md, and ADRs

### Build and CI

- Pin actions, gate deploys on tests, add Trivy and banned-word checks (#25)
- Submit the resolved Maven dependencies to GitHub (#18)
- Upgrade gitleaks-action to v3 and restrict workflow permissions

### Maintenance

- Bump the github-actions group across 1 directory with 5 updates (#15)
- Add GitHub Actions CI/deploy workflows, Dependabot, and Azure Terraform
- Add unit, Testcontainers Postgres integration, and 60-ticket evals
- Initialize Spring Boot 3.4 project config, Docker, and migrations


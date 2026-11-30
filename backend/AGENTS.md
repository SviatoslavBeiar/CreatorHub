# Backend guidance

- Use Java 25 and the checked-in Maven Wrapper. Run `sh ./mvnw --batch-mode verify` or `.\mvnw.cmd --batch-mode verify` on Windows. The POSIX wrapper requires `unzip` to verify and unpack the Maven ZIP. The integration test needs a running Docker engine.
- Organize code under `com.creatorhub` by business feature. Keep implementations and persistence models internal to the owning module. Expose cross-module operations through a small application API and use DTOs at HTTP boundaries.
- Use constructor injection, immutable DTOs and UUIDs for future persistent domain identifiers. Define transactions in application services.
- Add schema changes as new Liquibase changesets under `src/main/resources/db/changelog/`. Preserve applied changesets and keep Hibernate schema validation enabled.
- Validate incoming data with Bean Validation. Specify authorization for every new endpoint and test access alongside its normal behavior. Establish CSRF protection before adding browser endpoints that accept cookie credentials.
- Supply datasource credentials through the runtime environment. Keep secrets out of code, configuration defaults, test output and logs.

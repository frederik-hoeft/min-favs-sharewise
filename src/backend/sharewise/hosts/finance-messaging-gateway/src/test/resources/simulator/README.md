# Group Fact CLI Simulator (test-only)

`GroupFactCliSimulator` lives strictly under `src/test/java` so it is never packaged into the production `finance-messaging-gateway` JAR or OCI image (P9.6b D6, INV-6).

## Input format (JSON lines)

Each non-blank line is a JSON object representing one AMQP delivery:

| Field | Required | Notes |
| --- | --- | --- |
| `type` | yes | `groups.group-created.v1`, `groups.member-added.v1` or `groups.member-removed.v1` |
| `messageId` | no | Canonical lowercase UUID matching `body.eventId` |
| `contentType` | no | Defaults to `application/json`; `null` represents an absent property |
| `appId` | no | Defaults to `sharewise-groups` |
| `userId` | no | Broker publisher identity (never forwarded over HTTP) |
| `headers` | no | Object of AMQP headers (for example to test `__TypeId__` rejection) |
| `body` | yes | JSON object payload, or a raw string (useful for testing malformed payloads) |

`body.groupId` must be a canonical lowercase RFC 9562 UUIDv7.

See `sample-group-facts.jsonl` for examples of all three event types.

## Flags

```text
--target-url <URI>         HTTPS base URL (modulith or P9.6a internal port)
--transport-trust-anchor <pem>   CA that issued the target's TLS certificate
--credential-trust-anchor <pem>  Credential Signing CA
--signing-certificate <pem>      Signer certificate of finance-messaging-gateway
--signing-key <pem>              Private key of that certificate
--input <file>             JSON-lines input file (defaults to stdin)
--concurrency <N>          Parallel replay workers (default 1)
--connect-timeout-ms <ms>  HTTP connect timeout in ms (default 2000)
--request-timeout-ms <ms>  Limit of one HTTP attempt in ms (default 13000)
--fail-on-non-ack          Exit 1 if any message results in RETRY or DLQ
```

## Running locally

From `src/backend/sharewise`:

```bash
./mvnw -B -ntp -pl hosts/finance-messaging-gateway -am -Punit-tests test-compile dependency:build-classpath \
  -Dmdep.includeScope=test -Dmdep.outputFile=target/test-cp.txt
java -Djdk.httpclient.disableRetryConnect=true -cp "hosts/finance-messaging-gateway/target/test-classes:hosts/finance-messaging-gateway/target/classes:$(cat hosts/finance-messaging-gateway/target/test-cp.txt)" \
  de.hsh.favs.sharewise.messaging.simulator.GroupFactCliSimulator \
  --target-url https://localhost:8443 \
  --transport-trust-anchor transport-ca.pem \
  --credential-trust-anchor credential-ca.pem \
  --signing-certificate signer.pem \
  --signing-key signer-key.pem \
  --concurrency 4 \
  --input hosts/finance-messaging-gateway/src/test/resources/simulator/sample-group-facts.jsonl \
  --fail-on-non-ack
```

## Output

One line per processed message (no credentials, payloads or IDs):

```text
line=1 decision=ACK http_status=200 reason=COMMITTED elapsed_ms=12
summary total=3 ack=3 retry=0 dlq=0
```

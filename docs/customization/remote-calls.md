# Remote calls from risk evaluators

The risk engine invokes each evaluator on the calling thread. An extension can use
`RemoteCallExecutor` to overlap independent remote operations within an evaluator.

The SPI provides two implementations. `virtual-threads` starts a Java 21 virtual thread per call
and is selected by default. `mutiny` uses a Keycloak worker pool and a Mutiny timeout.
To select Mutiny, add this setting to `keycloak.conf` before building the server.

```properties
spi-remote-call-executor--provider-default=mutiny
```

Selecting an executor only affects code that explicitly submits remote calls.
Built-in evaluators run sequentially, including when the entire phase runs in the background.

## Example

Prepare immutable values on the evaluation thread. In this example, both clients are local variables
holding thread-safe clients independent of the Keycloak session. Both lookups take an IP address string.

```java
var executor = session.getProvider(RemoteCallExecutor.class);
var timeout = Duration.ofMillis(500);
String address = session.getContext().getConnection().getRemoteAddr();

var location = executor.execute(() -> geoClient.lookup(address), timeout);
var reputation = executor.execute(() -> reputationClient.lookup(address), timeout);

var locationData = location.toCompletableFuture().join();
var reputationData = reputation.toCompletableFuture().join();
return assess(realm, user, locationData, reputationData);
```

Keep session access, event queries, model reads, scoring, and audit writes on the caller.
A lambda referencing a field may capture the entire evaluator. The Java type system cannot
prevent this. Never pass session-bound providers, models, or lazy collections into a call.
Completion callbacks may also run on worker threads.

Handle failures and timeouts on the caller. Each submission has its own positive timeout.
A timeout completes the stage exceptionally and requests cancellation. A client may continue
working if it ignores interruption, so configure connection and response timeouts too.
Only enable retries for operations that are safe to repeat.

# Connection startup

How `PgConnections.connect(config)` turns a connection string into a ready
`CoreConnection`: host selection, transport, TLS negotiation, the startup
packet, and authentication. Source: `PgConnections.java`,
`StartupOrchestrator.java`, `TlsNegotiator.java`, `auth/*`. Related ADRs:
ADR-0009 (TLS and transport security), ADR-0010 (secret handling).

## Overall connect flow

```mermaid
flowchart TD
    start(["PgConnections.connect(config)"]) --> hosts["Iterate configured hosts<br/>honoring targetServerType<br/><i>(first acceptable host wins;<br/>connect errors fail over to the next)</i>"]
    hosts --> kind{"Host is a<br/>Unix socket path?"}

    kind -- yes --> unix["UnixSocketTransport.connect<br/><i>(no TLS on local sockets)</i>"]
    kind -- no --> tcp["SocketTransport.connect<br/><i>(plain TCP)</i>"]

    tcp --> neg{"sslnegotiation?"}
    neg -- "direct" --> direct["TlsNegotiator.upgrade<br/><i>TLS handshake immediately,<br/>no SSLRequest round trip.<br/>Requires sslmode=require+<br/>(no plaintext fallback)</i>"]
    neg -- "negotiated (default)" --> req["Send SSLRequest,<br/>server answers 'S' or 'N'"]
    req --> answer{"Server<br/>says?"}
    answer -- "'S'" --> handshake["TLS handshake<br/><i>(verify per sslmode:<br/>require / verify-ca / verify-full)</i>"]
    answer -- "'N'" --> allowed{"sslmode allows<br/>plaintext?"}
    allowed -- yes --> plain["Continue on plain TCP"]
    allowed -- no --> tlsfail["PgTlsException:<br/>server does not support TLS"]

    unix --> startup
    direct --> startup
    handshake --> startup
    plain --> startup

    startup["StartupOrchestrator.run()<br/><i>StartupMessage + authentication<br/>(see sequence below)</i>"] --> warn["Warn if transport is<br/>unauthenticated (no cert validation<br/>and no channel binding)"]
    warn --> boot["SessionBootstrap:<br/>apply session settings"]
    boot --> target{"Host satisfies<br/>targetServerType?"}
    target -- yes --> ready(["CoreConnection ready"])
    target -- no --> hosts
    tlsfail --> hosts
```

## Startup and authentication sequence

The `StartupOrchestrator` owns everything between "transport is up" and
`ReadyForQuery`. Shown here with SCRAM-SHA-256, the most involved path:

```mermaid
sequenceDiagram
    participant O as StartupOrchestrator
    participant A as Authenticator<br/>(StandardAuthenticator)
    participant W as WireChannel
    participant S as PostgreSQL

    O->>W: StartupMessage(user, database,<br/>protocol version, options)
    W->>S: bytes

    alt Server negotiates protocol down
        S-->>O: NegotiateProtocolVersion
        O->>O: accept lower minor version<br/>or fail
    end

    S-->>O: AuthenticationSASL (mechanisms)
    Note over O,A: enforce channel_binding=require here:<br/>SCRAM-SHA-256-PLUS must be offered on TLS
    O->>A: authentication request
    A->>W: SASLInitialResponse<br/>(client-first message)
    Note over A,W: every credential-bearing message is<br/>scrubbed from the reusable encoder<br/>buffer after the write (ADR-0010)
    S-->>A: AuthenticationSASLContinue<br/>(server-first: salt, iterations)
    A->>W: SASLResponse (client-final,<br/>with TLS channel binding if -PLUS)
    S-->>A: AuthenticationSASLFinal<br/>(server signature -- verified)
    S-->>O: AuthenticationOk
    Note over O: enforce require_auth<br/>(e.g. reject trust when a real<br/>method was required)

    loop Session parameters
        S-->>O: ParameterStatus<br/>(server_version, TimeZone, ...)
    end
    S-->>O: BackendKeyData<br/>(pid + secret, for query cancel)
    S-->>O: ReadyForQuery('I')
    O->>O: return StartupResult<br/>(params, key data, txn status)

    Note over A: finally: authenticator.cleanup()<br/>zeroes driver-held secrets,<br/>on failure paths too
```

Other auth methods short-circuit the SASL exchange: `AuthenticationOk`
immediately (trust), `CleartextPassword` (one `PasswordMessage`), or
`Md5Password` (one salted-hash `PasswordMessage`). `GSS`/`SSPI` are recognized
but not supported. `require_auth` and `channel_binding=require` are enforced
against whichever method the server actually picked.

## Auth method dispatch

```mermaid
flowchart TD
    req["First AuthenticationRequest<br/>from server"] --> m{"Which<br/>method?"}
    m -- "Ok (trust)" --> trust["No credentials sent.<br/>Fails if require_auth<br/>demands a real method"]
    m -- CleartextPassword --> clear["PasswordMessage<br/>with the plain password<br/><i>(only sane over TLS/local)</i>"]
    m -- Md5Password --> md5["PasswordMessage with<br/>md5(md5(pw+user)+salt)"]
    m -- SASL --> scram{"TLS active and<br/>SCRAM-SHA-256-PLUS<br/>offered?"}
    scram -- yes --> plus["SCRAM-SHA-256-PLUS<br/>with tls-server-end-point<br/>channel binding"]
    scram -- no --> plainScram["SCRAM-SHA-256<br/><i>(rejected if<br/>channel_binding=require)</i>"]
    m -- "GSS / SSPI" --> nope["PgAuthenticationException:<br/>unsupported"]
```

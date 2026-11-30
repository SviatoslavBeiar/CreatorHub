# ADR 0005. Problem Details and a same-origin HTTP client

**Status** Accepted

Standardize controller errors on RFC 9457 and use a field-level extension for request validation. Return controlled messages and exclude request data and internal exception messages from public server errors. Keep the security filter's deny-by-default behavior while authentication is deferred.

Use an application-owned HTTP client and request deadline in the browser. The client decodes Problem Details and treats other HTTP failures as failed requests. Feature code validates its successful responses and owns user-facing copy. Keep the same-origin proxy from ADR 0002 so environment changes do not require sending credentials to a configurable origin.

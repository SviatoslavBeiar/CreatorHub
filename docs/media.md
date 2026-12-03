# Media storage operations

The Media Library uses the existing private S3-compatible bucket. Local startup and development use the same credentials and storage endpoint as profile media. The [media contract](media-contract.md) lists the API, categories, quotas, and context-specific authorization.

## Upload and delivery

Nginx allows 251 MiB on the library collection route and streams the request upstream. Spring accepts at most 250 MiB per file and 251 MiB per request. At most three library upload requests can hold a slot on one process, from multipart preparation through storage finalization. Additional uploads get 429. Configure scratch disk for concurrent multipart bodies and bounded validation copies. Configure ingress request and connection limits before exposing the service publicly.

Library originals and thumbnails use separate fixed keys under `creator-media/{creatorId}/{mediaId}/`. The app serves them on the frontend origin. The exact delivery path is signed alongside the viewer session and expiry. The browser sends the HttpOnly cookie to the scoped path. Production requires HTTPS and Secure cookies. Issuance and delivery responses are private and no-store.

Each delivery checks the current authorized context before opening the object. Full reads return 200. One satisfiable byte range returns 206 and Content-Range. Invalid or multiple ranges return 416. HEAD returns headers without opening object data. The streaming proxy disables response buffering on content and thumbnail routes.

## Recovery

Applications can keep `UPLOADING`, `FAILED`, or `DELETING` records after a crash or transient storage error. Current quota includes their outstanding reservations or usage. Cleanup retries known generated keys in bounded batches after the configured retention or retry window. A successful cleanup leaves a `DELETED` record. Repeating deletion at the storage layer is safe.

If quota remains occupied after storage recovers, inspect lifecycle rows by creator, status, and timestamp. Confirm that the expected private bucket is reachable and the cleanup configuration enables regular retries. Preserve managed objects and their metadata during diagnosis. READY files can be intentionally unattached and should remain available in the Media Library.

The current deployment does not scan for malware or transcode. Video and audio playback depend on the browser and the uploaded codec. Downloaded files and bytes already sent cannot be recalled.

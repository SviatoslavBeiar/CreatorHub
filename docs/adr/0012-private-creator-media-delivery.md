# ADR 0012. Private creator media and authorized streaming

Status: accepted.

Reuse the profile bucket with separate server-generated object prefixes. Persist library ownership and recovery state in the existing media table. Serialize quota reservations and attachment changes using the creator account lock. Keep incomplete media private and reclaim failed and pending objects from bounded cleanup batches.

Attach an asset to one post at a time. Use the existing post version for attachments and preserve established audience rules. Only authorized full detail includes attachments. Provide path-bound HttpOnly grants for native playback. Authorize every new byte request before opening the private object. Use bounded single-range streams and attachment disposition for documents.

Application delivery adds proxy bandwidth and an authorization query per request. It allows immediate enforcement on new ranges after unfollow, account or session revocation, and post withdrawal. Bytes already delivered or in flight remain outside this guarantee. [Media contract](../media-contract.md)

# TODO (later)

- **Catalog ingest**: a way to create a book or issue together with its licence row (admin or import). Today only the sample data does it.

- **Rate limiting**: none in the app. Put it at a gateway (per user from the token, per IP for anonymous traffic).
- **Renewals**: `POST /loans/{id}/renew`. Open rules: how many times, whether a waiting list blocks it, whether the due date moves from now or from the old due date.
- **Web tests**: component tests for the three pages, and one Playwright run of sign-in, borrow, read, return (the script already exists in the working notes).

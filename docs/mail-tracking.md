# Email log

Deploy the matching Admin and API builds together. In Admin open **Email log**
(`/mail/list`). Admin and Manager roles can view recipients including Bcc,
subjects, provider references, action IDs, error reasons and event history.
Search by recipient, subject, tracking ID, action UUID or provider message ID.
Dates use the browser's local time. No historical emails are imported.

## Storage and delivery semantics

The control application creates snello_mail_logs and snello_mail_events in its
configured JDBC database on first use. Grant the application schema creation
rights or provision the tables from MailJournal ahead of time. Keep these tables
private and out of published CMS metadata. One trackingId covers a submission.
Each distinct recipient address has an independent history. The journal stores no HTML, attachments or raw webhook payloads. An optional encrypted
resend archive is described below. Subjects and
diagnostic text may still contain personal information.

* SNELLO_MAIL_TRACKING_ENABLED defaults to true. False stops new tracking.
* SNELLO_MAIL_TRACKING_RETENTION_DAYS defaults to 90. Older entries and events
  are removed at the next tracked submission. Zero disables cleanup.
* SNELLO_MAIL_TRACKING_PROVIDER defaults to generic. Select brevo or sendgrid
  before sending to enable provider-specific correlation headers.

POST /api/mail/send preserves sent and recipients and adds trackingId when
tracking is available. SMTP acceptance alone yields ACCEPTED. Test mailboxes
yield MOCK. DELIVERED requires a provider event and indicates acceptance by
the destination server. Open/click events appear in history only if supplied
by the provider. There is no automatic resend. A journal failure is logged
without retrying SMTP. A crash can leave a PENDING row with an unknown outcome.

GET /api/mail/logs accepts q, status, since (inclusive), until (exclusive)
in epoch milliseconds, and offset (default 0). The response contains up to 50
items and hasMore. GET /api/mail/logs/{trackingId}/events?recipient=... returns
the recipient timeline. URL-encode the recipient, including any plus sign.

## Provider setup

Use HTTPS and configure the provider only after the new backend is running.
The webhook endpoints are outside the interactive OIDC paths and fail closed
when the matching provider or credential is absent. Never use SMTP passwords
as webhook credentials.

* Brevo: set SNELLO_MAIL_TRACKING_PROVIDER=brevo and supply an independent
  random SNELLO_MAIL_TRACKING_WEBHOOK_SECRET via a secret manager. Configure
  a transactional webhook at /webhooks/mail/brevo with the custom header
  X-Snello-Secret set to that same secret. Subscribe to sent, delivered,
  deferred, bounce, blocked and error events. The SMTP header X-Mailin-custom
  carries the tracking ID. See [webhook authentication](https://developers.brevo.com/docs/secured-webhooks).
* SendGrid: set SNELLO_MAIL_TRACKING_PROVIDER=sendgrid and enable Signed Event
  Webhook at /webhooks/mail/sendgrid. Set SNELLO_MAIL_TRACKING_SENDGRID_PUBLIC_KEY
  to the base64 DER EC verification key. The SMTP X-SMTPAPI header includes
  unique_args.snello_id. Preserve the exact request bytes and the timestamp
  and signature headers at the proxy.
* Generic SMTP: the X-Snello-Tracking-Id header is available for relay log
  correlation. Enable the optional IMAP reader below to import standard failure reports.

Validate with an authorized test address. Compare trackingId with the Admin
entry and confirm that a provider notification adds the matching message ID
and delivery status. A successful send response alone cannot confirm delivery.

## Manual resend

In **Admin → Email log → Details**, choose **Resend to this recipient** and
confirm the address and subject. Admin and Manager can call
`POST /api/mail/logs/{trackingId}/resend` with `{"recipient":"one@example.org"}`.
The address selects an existing row. The server uses the saved address only,
with no CC or BCC, and the current SMTP configuration. A new tracking ID is
issued. The original timeline keeps its delivery status and adds a RESENT
event with the new ID. This is a new submission, not a replay of an Action.

* Set SNELLO_MAIL_TRACKING_RESEND_KEY to a base64-encoded random 32-byte key
  generated once with `openssl rand -base64 32`. Store it outside the database,
  in a secret shared across replicas. Changing the key makes old copies unreadable.
  With no key, SMTP still works and resend is unavailable.
* SNELLO_MAIL_TRACKING_RESEND_DAYS defaults to 7. Zero disables archiving.
  The encrypted copy expires immediately at its deadline. Physical cleanup runs
  at the next tracked submission or when the parent log is deleted. Treat backups
  as containing encrypted correspondence. Do not publish snello_mail_resend
  or snello_mail_imap through generic CMS endpoints.
* Only new messages without attachments and with a serialized payload up to
  1 MiB are archived. The snello_mail_resend table contains an AES-256-GCM
  envelope per recipient, bound to the row ID. No API returns the archived HTML.
* The original row is claimed once before contacting SMTP. A second attempt
  returns HTTP 409. On timeout or SMTP failure inspect the log before using
  the new attempt's row. Never assume that a lost response means no email went out.
  Previously generated links and codes are not refreshed.

## Optional IMAP bounce mailbox

Use a dedicated IMAPS folder with a valid TLS certificate. Set these variables
on the control or all-in-one deployment, using a secret for credentials.

```dotenv
SNELLO_MAIL_TRACKING_IMAP_ENABLED=true
SNELLO_MAIL_TRACKING_IMAP_HOST=imap.example.org
SNELLO_MAIL_TRACKING_IMAP_PORT=993
SNELLO_MAIL_TRACKING_IMAP_USERNAME=bounce@example.org
SNELLO_MAIL_TRACKING_IMAP_PASSWORD=
SNELLO_MAIL_TRACKING_IMAP_FOLDER=INBOX
SNELLO_MAIL_TRACKING_IMAP_EVERY=5m
SNELLO_MAIL_TRACKING_IMAP_BOUNCE_ADDRESS=bounce@example.org
```

The optional bounce address sets the envelope sender. Confirm that the relay
allows it and routes delivery failures to this mailbox. Relays that replace
the return path or omit original headers may require provider webhooks instead.

The reader opens the folder read-only, processes up to 100 messages per run
from the oldest UID, and remembers UIDVALIDITY plus a persistent UID cursor.
Use a dedicated folder to avoid scanning unrelated mail. Only multipart/report
messages up to 2 MiB with message/delivery-status and original headers carrying
X-Snello-Tracking-Id are correlated. The address must match a logged recipient.
Delayed reports yield DEFERRED. Failed reports yield SOFT_BOUNCE for 4.x.x
and HARD_BOUNCE otherwise. Free-form replies and unmatched reports are ignored.
Reports are informational and may be forged. They never trigger an automatic
resend, delete messages, or prove delivery. For Brevo prefer signed or
authenticated provider notifications when the relay handles bounces itself.

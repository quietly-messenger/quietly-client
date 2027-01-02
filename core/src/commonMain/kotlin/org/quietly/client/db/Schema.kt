package org.quietly.client.db

/** Tables and migrations. The version is `PRAGMA user_version`; each step runs once, in one transaction. */
internal object Schema {
    private val steps: List<List<String>> = listOf(
        listOf(
            // Single values: the account on this device and the user's settings.
            "CREATE TABLE account (key TEXT PRIMARY KEY, value BLOB NOT NULL) WITHOUT ROWID",
            "CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
            """
            CREATE TABLE contacts (
              user_id     TEXT PRIMARY KEY,
              username    TEXT NOT NULL,
              name        TEXT,                        -- given by the user, never leaves the device
              state       INTEGER NOT NULL,            -- ContactState
              verified_at INTEGER,
              muted       INTEGER NOT NULL DEFAULT 0,
              draft       TEXT,
              read_up_to  INTEGER NOT NULL DEFAULT 0,  -- messages.id
              added_at    INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE messages (
              id          INTEGER PRIMARY KEY AUTOINCREMENT,  -- local order of arrival, which is the display order
              chat        TEXT NOT NULL,                      -- user id of the other person
              sender      TEXT NOT NULL,                      -- user id of the author
              msg_id      TEXT NOT NULL,                      -- chosen by the author; (sender, msg_id) names a message
              kind        INTEGER NOT NULL,                   -- MessageKind
              body        TEXT,
              files       TEXT,                               -- names of attached files, for search
              reply_sender TEXT,
              reply_id    TEXT,
              reply_quote TEXT,
              sent_at     INTEGER NOT NULL,                   -- the author's clock
              server_at   INTEGER NOT NULL,                   -- the server's clock for the envelope; 0 while sending
              status      INTEGER NOT NULL,                   -- MessageStatus
              edit_rev    INTEGER NOT NULL DEFAULT 0,
              edited_at   INTEGER,
              deleted     INTEGER NOT NULL DEFAULT 0,
              UNIQUE (sender, msg_id)
            )
            """,
            "CREATE INDEX messages_by_chat ON messages (chat, id)",
            // What a message said before an edit, for "Details".
            "CREATE TABLE edits (message INTEGER NOT NULL REFERENCES messages ON DELETE CASCADE, rev INTEGER NOT NULL, body TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (message, rev)) WITHOUT ROWID",
            """
            CREATE TABLE reactions (
              message INTEGER NOT NULL REFERENCES messages ON DELETE CASCADE,
              user_id TEXT NOT NULL,
              emoji   TEXT,                            -- NULL: taken back, kept so that an older one cannot return
              ts      INTEGER NOT NULL,
              PRIMARY KEY (message, user_id)
            ) WITHOUT ROWID
            """,
            """
            CREATE TABLE attachments (
              message    INTEGER NOT NULL REFERENCES messages ON DELETE CASCADE,
              position   INTEGER NOT NULL,
              kind       INTEGER NOT NULL,             -- AttachmentKind
              state      INTEGER NOT NULL,             -- AttachmentState
              object_id  TEXT,
              enc_key    BLOB,
              digest     BLOB,
              size       INTEGER NOT NULL,
              expires_at INTEGER,
              mime       TEXT NOT NULL,
              name       TEXT,
              width      INTEGER,
              height     INTEGER,
              thumb      BLOB,                         -- ThumbHash
              file       TEXT,                         -- name of the encrypted file in the attachment folder
              write_key  BLOB,
              PRIMARY KEY (message, position)
            ) WITHOUT ROWID
            """,
            // External content: the text is stored once, in messages, and the index follows through the triggers.
            "CREATE VIRTUAL TABLE search USING fts5(body, files, content = 'messages', content_rowid = 'id', tokenize = 'unicode61 remove_diacritics 0', prefix = '2 3')",
            "INSERT INTO search (search, rank) VALUES ('secure-delete', 1)",
            "CREATE TRIGGER search_insert AFTER INSERT ON messages BEGIN INSERT INTO search (rowid, body, files) VALUES (new.id, new.body, new.files); END",
            "CREATE TRIGGER search_delete AFTER DELETE ON messages BEGIN INSERT INTO search (search, rowid, body, files) VALUES ('delete', old.id, old.body, old.files); END",
            """
            CREATE TRIGGER search_update AFTER UPDATE OF body, files ON messages BEGIN
              INSERT INTO search (search, rowid, body, files) VALUES ('delete', old.id, old.body, old.files);
              INSERT INTO search (rowid, body, files) VALUES (new.id, new.body, new.files);
            END
            """,
        ),
        // Protocol v2: who we talk to, with which keys, and what is still on its way.
        listOf(
            "ALTER TABLE contacts ADD COLUMN aik BLOB",                          // pinned account key
            "ALTER TABLE contacts ADD COLUMN list BLOB",                         // pinned device list
            "ALTER TABLE contacts ADD COLUMN list_ref TEXT",                     // its version and hash as messages carry them
            "ALTER TABLE contacts ADD COLUMN fingerprint BLOB",
            "ALTER TABLE contacts ADD COLUMN stopped INTEGER NOT NULL DEFAULT 0", // verified before, and the account key changed
            "ALTER TABLE contacts ADD COLUMN gone INTEGER NOT NULL DEFAULT 0",    // the server does not know the account any more
            "ALTER TABLE contacts ADD COLUMN token BLOB",                        // their contact token
            "ALTER TABLE contacts ADD COLUMN token_ver INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE contacts ADD COLUMN token_dev INTEGER NOT NULL DEFAULT 0", // the device that it came from
            "ALTER TABLE contacts ADD COLUMN intro BLOB",                        // their intro token
            "ALTER TABLE contacts ADD COLUMN looked_up INTEGER NOT NULL DEFAULT 0",
            """
            CREATE TABLE devices (
              user_id        TEXT NOT NULL,            -- a contact, or this account for its other devices
              device_id      INTEGER NOT NULL,
              ident          BLOB NOT NULL,
              peer           BLOB,                     -- NULL once removed
              is_primary     INTEGER NOT NULL,
              created_at     INTEGER NOT NULL,         -- from its record
              added_at       INTEGER NOT NULL,         -- when this device learned about it
              last_manifest  INTEGER NOT NULL DEFAULT 0,
              generation     INTEGER NOT NULL DEFAULT 0,  -- highest of own and confirmed sessions
              confirmed_once INTEGER NOT NULL DEFAULT 0,
              restored       INTEGER NOT NULL DEFAULT 0,  -- the next generation jumps
              starts         INTEGER NOT NULL DEFAULT 0,  -- sessions started without an answer
              started_at     INTEGER NOT NULL DEFAULT 0,
              first_start    INTEGER NOT NULL DEFAULT 0,  -- the first of these starts
              bad_row        INTEGER NOT NULL DEFAULT 0,  -- envelopes in a row that could not be read
              start_over     INTEGER NOT NULL DEFAULT 0,  -- 1: all sessions are broken, begin with "rs"
              start_over_at  INTEGER,                     -- the latest time for it, without a message of the user
              started_over   INTEGER NOT NULL DEFAULT 0,
              hello_ver      INTEGER NOT NULL DEFAULT 0,  -- version of our token that was sent
              hello_at       INTEGER NOT NULL DEFAULT 0,
              hello_due      INTEGER,
              waiting_since  INTEGER NOT NULL DEFAULT 0,  -- sending in sessions of theirs that are not confirmed
              check_at       INTEGER,                     -- when to look for something to send
              PRIMARY KEY (user_id, device_id)
            ) WITHOUT ROWID
            """,
            """
            CREATE TABLE sessions (
              id          INTEGER PRIMARY KEY AUTOINCREMENT,
              user_id     TEXT NOT NULL,
              device_id   INTEGER NOT NULL,
              tag         BLOB NOT NULL,
              blob        BLOB NOT NULL,
              info        BLOB NOT NULL,
              created_seq INTEGER NOT NULL,            -- position in the order of received envelopes
              first_seq   INTEGER,                     -- of the first envelope that decrypted
              recovery    INTEGER NOT NULL DEFAULT 0,  -- started after a failure: its first messages say so
              rs          INTEGER NOT NULL DEFAULT 0,  -- the peer says so: 1 waits for confirmation, 2 done
              held_token  BLOB,                        -- from a "hello" that waits for confirmation
              acked_at    INTEGER NOT NULL DEFAULT 0,
              answer_at   INTEGER,                     -- when an empty answer is due
              answers     INTEGER NOT NULL DEFAULT 0,  -- how many went out for the same reason
              heard       INTEGER NOT NULL DEFAULT 0   -- position of the newest message, in the same order as created_seq
            )
            """,
            "CREATE INDEX sessions_by_device ON sessions (user_id, device_id)",
            "CREATE TABLE manifests (id INTEGER PRIMARY KEY, spk_id INTEGER NOT NULL, spk BLOB NOT NULL, created_at INTEGER NOT NULL, upload BLOB, replaced_at INTEGER)",
            "CREATE TABLE one_time (id INTEGER PRIMARY KEY, manifest INTEGER NOT NULL REFERENCES manifests ON DELETE CASCADE, key BLOB NOT NULL, used_at INTEGER)",
            // The public state of this account, for a server that was set back to a backup (§14.2). Key and list are in `account`.
            "CREATE TABLE own_records (device_id INTEGER PRIMARY KEY, record BLOB NOT NULL)",
            "CREATE TABLE own_resets (id INTEGER PRIMARY KEY, statement BLOB NOT NULL, sig BLOB NOT NULL)",
            "CREATE TABLE own_ids (device_id INTEGER PRIMARY KEY)", // every one that any list of this account ever had
            "CREATE TABLE replays (replay BLOB PRIMARY KEY, manifest INTEGER NOT NULL REFERENCES manifests ON DELETE CASCADE) WITHOUT ROWID",
            "CREATE TABLE seen (id TEXT PRIMARY KEY, sha BLOB NOT NULL, at INTEGER NOT NULL) WITHOUT ROWID",
            "CREATE INDEX seen_by_sha ON seen (sha)",
            // What has to reach a contact, as content and not yet encrypted.
            """
            CREATE TABLE contents (
              id         INTEGER PRIMARY KEY AUTOINCREMENT,
              user_id    TEXT NOT NULL,
              device_id  INTEGER,                      -- NULL: every device of the user
              session    INTEGER,                      -- only for an answer that belongs to one session
              msg_id     TEXT NOT NULL,
              kind       TEXT NOT NULL,
              body       TEXT NOT NULL,                -- JSON without the fields that depend on the device
              ts         INTEGER NOT NULL,
              message    INTEGER REFERENCES messages ON DELETE CASCADE,
              copy_of    INTEGER REFERENCES messages ON DELETE CASCADE,  -- for own devices: what this is a copy of
              ready      INTEGER NOT NULL DEFAULT 1,   -- 0 while its attachments are not uploaded
              due        INTEGER NOT NULL,
              created_at INTEGER NOT NULL
            )
            """,
            "CREATE INDEX contents_by_user ON contents (user_id, id)",
            "CREATE INDEX contents_by_message ON contents (message)",
            "CREATE INDEX contents_by_copy ON contents (copy_of)",
            "CREATE TABLE deliveries (content INTEGER NOT NULL REFERENCES contents ON DELETE CASCADE, device_id INTEGER NOT NULL, session INTEGER NOT NULL, accepted INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL, again INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (content, device_id, session)) WITHOUT ROWID",
            "CREATE TABLE receipts_in (content INTEGER NOT NULL REFERENCES contents ON DELETE CASCADE, device_id INTEGER NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (content, device_id)) WITHOUT ROWID",
            // Sealed once, sent until the server takes it. Never sealed again in the same session.
            """
            CREATE TABLE outbox (
              id        INTEGER PRIMARY KEY AUTOINCREMENT,
              content   INTEGER NOT NULL REFERENCES contents ON DELETE CASCADE,
              user_id   TEXT NOT NULL,
              device_id INTEGER NOT NULL,
              session   INTEGER NOT NULL REFERENCES sessions ON DELETE CASCADE,
              sealed    BLOB NOT NULL,
              quiet     INTEGER NOT NULL,
              until     INTEGER,                       -- a first message is worthless after this
              rejected  INTEGER NOT NULL DEFAULT 0,    -- the contact token was refused
              tries     INTEGER NOT NULL DEFAULT 0,
              next_try  INTEGER NOT NULL DEFAULT 0
            )
            """,
            "CREATE INDEX outbox_by_session ON outbox (session)",
            "CREATE INDEX outbox_by_content ON outbox (content)",
            "CREATE TABLE receipts_out (user_id TEXT NOT NULL, msg_id TEXT NOT NULL, device_id INTEGER NOT NULL, due INTEGER NOT NULL, quiet INTEGER NOT NULL, PRIMARY KEY (user_id, msg_id, device_id)) WITHOUT ROWID", // device 0: all. quiet: goes along with another one if it can
            // Received in a session that is not confirmed yet.
            """
            CREATE TABLE held (
              id        INTEGER PRIMARY KEY AUTOINCREMENT,
              user_id   TEXT NOT NULL,
              device_id INTEGER NOT NULL,
              tag       BLOB NOT NULL,                 -- of the session, which may be gone by then
              content   BLOB NOT NULL,
              visible   INTEGER NOT NULL,              -- text and photos, which outlive their session
              server_ts INTEGER NOT NULL,
              at        INTEGER NOT NULL,
              message   INTEGER                        -- shown after a day, with a mark
            )
            """,
            // Edits, reactions, deletions and receipts for a message that is not here yet.
            """
            CREATE TABLE early (
              id        INTEGER PRIMARY KEY AUTOINCREMENT,
              user_id   TEXT NOT NULL,                 -- who sent it
              chat      TEXT NOT NULL,
              ref_user  TEXT NOT NULL,
              ref_id    TEXT NOT NULL,
              del       INTEGER NOT NULL,              -- deletions have room of their own
              content   BLOB NOT NULL,
              server_ts INTEGER NOT NULL,
              at        INTEGER NOT NULL
            )
            """,
            "CREATE INDEX early_by_ref ON early (ref_user, ref_id)",
            "CREATE TABLE parked (id TEXT PRIMARY KEY, sealed BLOB NOT NULL, tier TEXT NOT NULL, server_ts INTEGER NOT NULL, at INTEGER NOT NULL) WITHOUT ROWID",
            "ALTER TABLE messages ADD COLUMN unconfirmed INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE messages ADD COLUMN claimed_at INTEGER", // the time inside the message as the sender wrote it, for the edit window
            // Messages that were here once, so that a repeat does not bring back what was deleted.
            "CREATE TABLE ids (sender TEXT NOT NULL, msg_id TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (sender, msg_id)) WITHOUT ROWID",
            "ALTER TABLE attachments ADD COLUMN moved INTEGER NOT NULL DEFAULT 0", // encrypted bytes that are up or down so far
            "ALTER TABLE attachments ADD COLUMN tries INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE attachments ADD COLUMN next_try INTEGER NOT NULL DEFAULT 0",
            // Photos and files once more, for the other devices of this account (§10.2).
            """
            CREATE TABLE own_files (
              content    INTEGER NOT NULL REFERENCES contents ON DELETE CASCADE,
              position   INTEGER NOT NULL,
              file       TEXT,
              size       INTEGER NOT NULL,
              enc_key    BLOB NOT NULL,
              digest     BLOB NOT NULL,
              write_key  BLOB NOT NULL,
              object_id  TEXT,
              expires_at INTEGER,
              done       INTEGER NOT NULL DEFAULT 0,
              tries      INTEGER NOT NULL DEFAULT 0,
              next_try   INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (content, position)
            ) WITHOUT ROWID
            """,
            // What the new device called itself. Only the main device knows it.
            "CREATE TABLE device_names (device_id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
            // Objects that the server should delete.
            "CREATE TABLE trash (object_id TEXT PRIMARY KEY, write_key BLOB NOT NULL) WITHOUT ROWID",
        ),
    )

    fun migrate(db: SqlDatabase) {
        val version = db.query("PRAGMA user_version") { it.int(0) }.single()
        if (version > steps.size) throw DatabaseException("this data was written by a newer version of Quietly")
        for (v in version until steps.size) {
            db.transaction {
                steps[v].forEach { db.execute(it.trimIndent()) }
                db.execute("PRAGMA user_version = ${v + 1}")
            }
        }
    }
}

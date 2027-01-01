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

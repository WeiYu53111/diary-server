"""Exercise SQLite failure paths on synthetic data. Optional input supplies Room table definitions only."""
import argparse
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile


def schema(source):
    if not source:
        return [
            "CREATE TABLE JournalDraft(owner TEXT,slot TEXT,body TEXT,PRIMARY KEY(owner,slot))",
            "CREATE TABLE JournalEntry(owner TEXT,id TEXT,day TEXT,created TEXT,body TEXT,"
            "version INTEGER,operation TEXT,sending TEXT,problem TEXT,PRIMARY KEY(owner,id))"
        ]
    db = sqlite3.connect(source.resolve().as_uri() + '?mode=ro&immutable=1', uri=True)
    try:
        return [row[0] for row in db.execute(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name IN ('JournalEntry','JournalDraft')")]
    finally:
        db.close()


def verify(path):
    db = sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)
    try:
        assert db.execute("PRAGMA integrity_check").fetchone() == ("ok",)
        assert db.execute("SELECT body FROM JournalDraft").fetchall() == [('draft',)]
        assert db.execute("SELECT body,operation,sending FROM JournalEntry").fetchall() == [('later','op2','op1')]
    finally:
        db.close()


def check(directory, definitions):
    path = directory / 'synthetic.db'
    db = sqlite3.connect(path)
    db.execute("PRAGMA journal_mode=WAL")
    for definition in definitions:
        db.execute(definition)
    db.execute("INSERT INTO JournalDraft(owner,slot,body) VALUES('test','','draft')")
    db.execute("INSERT INTO JournalEntry(owner,id,day,created,body,version,operation,sending) "
               "VALUES('test','id','day','time','later',1,'op2','op1')")
    db.commit()
    db.close()
    crash = subprocess.run([sys.executable, '-c', """
import os,sqlite3,sys
db=sqlite3.connect(sys.argv[1])
db.execute("DELETE FROM JournalDraft")
db.execute("UPDATE JournalEntry SET operation=NULL, sending=NULL")
os._exit(42)
""", str(path)])
    assert crash.returncode == 42
    verify(path)
    db = sqlite3.connect(path)
    pages = db.execute("PRAGMA page_count").fetchone()[0]
    db.execute(f"PRAGMA max_page_count={pages}")
    try:
        with db:
            db.execute("DELETE FROM JournalDraft")
            db.execute("UPDATE JournalEntry SET body=zeroblob(1048576)")
    except sqlite3.OperationalError as exc:
        assert 'full' in str(exc).lower(), exc
    else:
        raise AssertionError('expected SQLITE_FULL')
    backup = directory / 'snapshot.db'
    snapshot = sqlite3.connect(backup)
    db.backup(snapshot)
    snapshot.execute("PRAGMA journal_mode=DELETE").fetchone()
    snapshot.close()
    db.close()
    verify(path)
    damaged = directory / 'damaged.db'
    shutil.copyfile(backup, damaged)
    with damaged.open('r+b') as stream:
        stream.write(b'invalid sqlite!!')
    try:
        verify(damaged)
    except sqlite3.DatabaseError:
        pass
    else:
        raise AssertionError('corrupt header was accepted')
    recovered = directory / 'recovered.db'
    shutil.copyfile(backup, recovered)
    verify(recovered)
    print('PASS: process exit, SQLITE_FULL rollback, corruption detection, snapshot recovery')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--room-schema', type=Path, help='Optional closed test database for table definitions')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp), schema(args.room_schema))

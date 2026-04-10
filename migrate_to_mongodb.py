"""
migrate_to_mongodb.py
=====================
Phase II – SOEN 363 Bugnado Project

Migrates the MIMIC-III relational SQLite database to a MongoDB document database.

Document Model (Step 1-5 from NoSQL Part 1 slides):
  Collection: patients
    Key: "Patient:<patient_id>"
    Document:
      {
        "_id": "Patient:<patient_id>",
        "patient_id": int,
        "gender": str,
        "birthday": str,
        "date_of_death": str | null,
        "admissions": [
          {
            "admission_id": int,
            "admission_time": str,
            "discharge_time": str,
            "time_of_death": str | null,
            "type": str,
            "admission_location": str,
            "discharge_location": str,
            "icu_stays": [
              {
                "icu_id": int,
                "in_time": str,
                "out_time": str,
                "entry_time": str,
                "exit_time": str,
                "first_care_unit": str,
                "last_care_unit": str,
                "first_ward": int | null,
                "last_ward": int | null
              }
            ],
            "diagnoses": [
              {
                "seq_num": int,
                "icd9_code": str,
                "short_title": str,
                "long_title": str
              }
            ],
            "clinical_notes": [
              {
                "note_id": int,
                "chart_date": str,
                "chart_time": str | null,
                "store_time": str | null,
                "category": str,
                "description": str,
                "is_error": str,
                "text": str,
                "physician": int | null
              }
            ]
          }
        ]
      }

  Collection: icd_codes
    Key: "ICD:<icd9_code>"
    Document: { "_id": "ICD:<icd9_code>", "icd9_code": str, "short_title": str, "long_title": str }
"""

import sqlite3
import sys
from pymongo import MongoClient, InsertOne
from pymongo.errors import BulkWriteError

# ── Configuration ────────────────────────────────────────────────────────────
SQLITE_PATH = "/Users/luuuuuu/Desktop/363Proj/mimic_iii.db"
MONGO_URI   = "mongodb://localhost:27017"
MONGO_DB    = "mimic_iii"
BATCH_SIZE  = 500   # number of patient documents per bulk insert

# ── Helpers ──────────────────────────────────────────────────────────────────

def dict_rows(cursor, query, params=()):
    cursor.execute(query, params)
    cols = [d[0] for d in cursor.description]
    return [dict(zip(cols, row)) for row in cursor.fetchall()]


def migrate_icd(sqlite_conn, mongo_db):
    """Step 1-5 for ICD table → icd_codes collection (reference collection)."""
    print("Migrating ICD codes …", end=" ", flush=True)
    cur = sqlite_conn.cursor()
    rows = dict_rows(cur, "SELECT icd9_code, short_title, long_title FROM ICD")

    docs = []
    for r in rows:
        docs.append({
            "_id":         f"ICD:{r['icd9_code']}",
            "icd9_code":   r["icd9_code"],
            "short_title": r["short_title"],
            "long_title":  r["long_title"],
        })

    if docs:
        col = mongo_db["icd_codes"]
        col.drop()
        col.insert_many(docs, ordered=False)
        col.create_index("icd9_code")
    print(f"{len(docs)} documents inserted.")
    return {r["icd9_code"]: r for r in rows}   # return lookup dict


def build_icu_map(sqlite_conn):
    """Load all ICU stays keyed by admission_id."""
    cur = sqlite_conn.cursor()
    rows = dict_rows(cur, """
        SELECT icu_id, admission_id, patient_id,
               in_time, out_time, entry_time, exit_time,
               first_care_unit, last_care_unit, first_ward, last_ward
        FROM ICU_CCU
    """)
    m = {}
    for r in rows:
        m.setdefault(r["admission_id"], []).append({
            "icu_id":          r["icu_id"],
            "in_time":         r["in_time"],
            "out_time":        r["out_time"],
            "entry_time":      r["entry_time"],
            "exit_time":       r["exit_time"],
            "first_care_unit": r["first_care_unit"],
            "last_care_unit":  r["last_care_unit"],
            "first_ward":      r["first_ward"],
            "last_ward":       r["last_ward"],
        })
    return m


def build_diagnosis_map(sqlite_conn, icd_lookup):
    """Load all diagnoses keyed by admission_id, with ICD info denormalised in."""
    cur = sqlite_conn.cursor()
    rows = dict_rows(cur, """
        SELECT admission_id, icd9_code, seq_num
        FROM Diagnosis
        ORDER BY admission_id, seq_num
    """)
    m = {}
    for r in rows:
        icd = icd_lookup.get(r["icd9_code"], {})
        m.setdefault(r["admission_id"], []).append({
            "seq_num":     r["seq_num"],
            "icd9_code":   r["icd9_code"],
            "short_title": icd.get("short_title"),
            "long_title":  icd.get("long_title"),
        })
    return m


def build_notes_map(sqlite_conn):
    """Load all clinical notes keyed by admission_id."""
    cur = sqlite_conn.cursor()
    rows = dict_rows(cur, """
        SELECT note_id, patient_id, admission_id,
               chart_date, chart_time, store_time,
               category, description, is_error, text, physician
        FROM ClinicalNotes
    """)
    m = {}
    for r in rows:
        key = r["admission_id"]   # may be None for notes without an admission
        m.setdefault(key, []).append({
            "note_id":     r["note_id"],
            "chart_date":  r["chart_date"],
            "chart_time":  r["chart_time"],
            "store_time":  r["store_time"],
            "category":    r["category"],
            "description": r["description"],
            "is_error":    r["is_error"],
            "text":        r["text"],
            "physician":   r["physician"],
        })
    return m


def build_admission_map(sqlite_conn, icu_map, diag_map, notes_map):
    """Load all admissions keyed by patient_id, embedding nested collections."""
    cur = sqlite_conn.cursor()
    rows = dict_rows(cur, """
        SELECT admission_id, patient_id,
               admission_time, discharge_time, time_of_death,
               type, admission_location, discharge_location
        FROM Admission
    """)
    m = {}
    for r in rows:
        aid = r["admission_id"]
        m.setdefault(r["patient_id"], []).append({
            "admission_id":       aid,
            "admission_time":     r["admission_time"],
            "discharge_time":     r["discharge_time"],
            "time_of_death":      r["time_of_death"],
            "type":               r["type"],
            "admission_location": r["admission_location"],
            "discharge_location": r["discharge_location"],
            "icu_stays":          icu_map.get(aid, []),
            "diagnoses":          diag_map.get(aid, []),
            "clinical_notes":     notes_map.get(aid, []),
        })
    return m


def migrate_patients(sqlite_conn, mongo_db, admission_map):
    """Step 1-5: Patient table → patients collection with embedded admissions."""
    print("Migrating patients …")
    cur = sqlite_conn.cursor()
    cur.execute("SELECT COUNT(*) FROM Patient")
    total = cur.fetchone()[0]
    print(f"  Total patients: {total}")

    col = mongo_db["patients"]
    col.drop()

    cur.execute("""
        SELECT patient_id, gender, birthday, date_of_death
        FROM Patient
    """)
    cols = [d[0] for d in cur.description]

    batch = []
    inserted = 0

    for row in cur:
        r = dict(zip(cols, row))
        pid = r["patient_id"]
        doc = {
            "_id":           f"Patient:{pid}",
            "patient_id":    pid,
            "gender":        r["gender"],
            "birthday":      r["birthday"],
            "date_of_death": r["date_of_death"],
            "admissions":    admission_map.get(pid, []),
        }
        batch.append(InsertOne(doc))

        if len(batch) >= BATCH_SIZE:
            try:
                col.bulk_write(batch, ordered=False)
            except BulkWriteError as e:
                print(f"  BulkWriteError (some docs skipped): {e.details.get('nInserted')} inserted")
            inserted += len(batch)
            batch = []
            print(f"  … {inserted}/{total}", end="\r", flush=True)

    if batch:
        try:
            col.bulk_write(batch, ordered=False)
        except BulkWriteError as e:
            print(f"  BulkWriteError: {e.details}")
        inserted += len(batch)

    # Indexes for common query patterns
    print(f"\n  Creating indexes …")
    col.create_index("patient_id")
    col.create_index("admissions.admission_id")
    col.create_index("admissions.type")
    col.create_index("admissions.admission_location")
    col.create_index("admissions.icu_stays.first_care_unit")
    col.create_index("admissions.diagnoses.icd9_code")
    col.create_index("admissions.clinical_notes.category")

    print(f"  {inserted} patient documents inserted.")


# ── Main ──────────────────────────────────────────────────────────────────────

def main():
    print("=== SOEN 363 Phase II – MIMIC-III → MongoDB Migration ===\n")

    print(f"Connecting to SQLite: {SQLITE_PATH}")
    sqlite_conn = sqlite3.connect(SQLITE_PATH)
    sqlite_conn.row_factory = None   # we handle rows manually

    print(f"Connecting to MongoDB: {MONGO_URI}")
    mongo_client = MongoClient(MONGO_URI, serverSelectionTimeoutMS=5000)
    # Ping to confirm connection
    mongo_client.admin.command("ping")
    print("MongoDB connection OK.\n")

    mongo_db = mongo_client[MONGO_DB]

    # Step 1 – ICD reference collection
    icd_lookup = migrate_icd(sqlite_conn, mongo_db)

    # Pre-load relational tables into memory for fast embedding
    print("Loading ICU stays into memory …", end=" ", flush=True)
    icu_map = build_icu_map(sqlite_conn)
    print(f"{sum(len(v) for v in icu_map.values())} rows")

    print("Loading diagnoses into memory …", end=" ", flush=True)
    diag_map = build_diagnosis_map(sqlite_conn, icd_lookup)
    print(f"{sum(len(v) for v in diag_map.values())} rows")

    print("Loading clinical notes into memory …", end=" ", flush=True)
    notes_map = build_notes_map(sqlite_conn)
    print(f"{sum(len(v) for v in notes_map.values())} rows")

    print("Building admission documents …", end=" ", flush=True)
    admission_map = build_admission_map(sqlite_conn, icu_map, diag_map, notes_map)
    print(f"{sum(len(v) for v in admission_map.values())} admissions across {len(admission_map)} patients")

    # Step 2-5 – Patient documents with embedded admissions
    migrate_patients(sqlite_conn, mongo_db, admission_map)

    sqlite_conn.close()
    mongo_client.close()

    print("\n=== Migration complete ===")
    print(f"Database: {MONGO_DB}")
    print("Collections:")
    print("  patients   – Patient documents with embedded admissions, ICU stays,")
    print("               diagnoses (ICD info denormalised), and clinical notes.")
    print("  icd_codes  – ICD-9 reference documents.")


if __name__ == "__main__":
    main()

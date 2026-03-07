import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.util.HashSet;
import java.util.Set;

public class CreateDB {

    private static final String DB_URL = "jdbc:sqlite:mimic_iii.db";
    // Adjust this path if running from a different directory
    private static final Path BASE_PATH = Paths.get("MIMIC-III").toAbsolutePath();

    // Sets for validation
    private static final Set<Integer> validPatientIds = new HashSet<>();
    private static final Set<Integer> validAdmissionIds = new HashSet<>();
    private static final Set<String> validIcdCodes = new HashSet<>();

    public static void main(String[] args) {
        // Delete existing DB file
        try {
            Files.deleteIfExists(Paths.get("mimic_iii.db"));
            System.out.println("Deleted existing database file.");
        } catch (IOException e) {
            System.err.println("Could not delete existing DB file: " + e.getMessage());
        }

        try (Connection conn = DriverManager.getConnection(DB_URL)) {
            if (conn != null) {
                // Enable foreign keys
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("PRAGMA foreign_keys = ON;");
                }

                createTables(conn);
                importData(conn);

                System.out.println("Done.");
            }
        } catch (SQLException e) {
            System.err.println("Database error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void createTables(Connection conn) throws SQLException {
        System.out.println("Creating tables...");
        try (Statement stmt = conn.createStatement()) {
            // Patient
            stmt.execute("CREATE TABLE IF NOT EXISTS Patient (" +
                    "patient_id INTEGER PRIMARY KEY," +
                    "gender TEXT," +
                    "birthday TEXT," +
                    "date_of_death TEXT" +
                    ")");

            // Admission
            stmt.execute("CREATE TABLE IF NOT EXISTS Admission (" +
                    "admission_id INTEGER PRIMARY KEY," +
                    "patient_id INTEGER," +
                    "admission_time TEXT," +
                    "discharge_time TEXT," +
                    "time_of_death TEXT," +
                    "type TEXT," +
                    "admission_location TEXT," +
                    "discharge_location TEXT," +
                    "FOREIGN KEY(patient_id) REFERENCES Patient(patient_id)" +
                    ")");

            // ICU_CCU
            stmt.execute("CREATE TABLE IF NOT EXISTS ICU_CCU (" +
                    "icu_id INTEGER PRIMARY KEY," +
                    "admission_id INTEGER," +
                    "patient_id INTEGER," +
                    "in_time TEXT," +
                    "out_time TEXT," +
                    "entry_time TEXT," +
                    "exit_time TEXT," +
                    "first_care_unit TEXT," +
                    "last_care_unit TEXT," +
                    "first_ward INTEGER," +
                    "last_ward INTEGER," +
                    "FOREIGN KEY(admission_id) REFERENCES Admission(admission_id)," +
                    "FOREIGN KEY(patient_id) REFERENCES Patient(patient_id)" +
                    ")");

            // ICD
            stmt.execute("CREATE TABLE IF NOT EXISTS ICD (" +
                    "icd9_code TEXT PRIMARY KEY," +
                    "short_title TEXT," +
                    "long_title TEXT" +
                    ")");

            // ClinicalNotes
            stmt.execute("CREATE TABLE IF NOT EXISTS ClinicalNotes (" +
                    "note_id INTEGER PRIMARY KEY," +
                    "patient_id INTEGER," +
                    "admission_id INTEGER," +
                    "chart_date TEXT," +
                    "chart_time TEXT," +
                    "store_time TEXT," +
                    "category TEXT," +
                    "description TEXT," +
                    "is_error TEXT," +
                    "text TEXT," +
                    "physician INTEGER," +
                    "FOREIGN KEY(patient_id) REFERENCES Patient(patient_id)," +
                    "FOREIGN KEY(admission_id) REFERENCES Admission(admission_id)" +
                    ")");

            // Diagnosis
            stmt.execute("CREATE TABLE IF NOT EXISTS Diagnosis (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "admission_id INTEGER," +
                    "patient_id INTEGER," +
                    "icd9_code TEXT," +
                    "seq_num INTEGER," +
                    "FOREIGN KEY(admission_id) REFERENCES Admission(admission_id)," +
                    "FOREIGN KEY(patient_id) REFERENCES Patient(patient_id)," +
                    "FOREIGN KEY(icd9_code) REFERENCES ICD(icd9_code)" +
                    ")");
        }
        System.out.println("Tables created.");
    }

    private static void importData(Connection conn) {
        // 1. Patient
        importPatients(conn);
        // 2. Admission
        importAdmissions(conn);
        // 3. ICD
        importICD(conn);
        // 4. ICU_CCU
        importICU_CCU(conn);
        // 5. ClinicalNotes
        importClinicalNotes(conn);
        // 6. Diagnosis
        importDiagnoses(conn);
    }

    private static void importPatients(Connection conn) {
        String sql = "INSERT OR IGNORE INTO Patient (patient_id, gender, birthday, date_of_death) VALUES (?, ?, ?, ?)";
        Path path = BASE_PATH.resolve("PATIENTS/PATIENTS_sorted.csv");
        System.out.println("Importing Patients from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            for (CSVRecord record : csvParser) {
                String pidStr = record.get("SUBJECT_ID");
                if (pidStr == null || pidStr.isEmpty())
                    continue;

                int pid = Integer.parseInt(pidStr.trim());
                validPatientIds.add(pid);

                pstmt.setInt(1, pid);
                pstmt.setString(2, record.get("GENDER"));
                pstmt.setString(3, record.get("DOB"));
                String dod = record.get("DOD");
                pstmt.setString(4, (dod != null && !dod.isEmpty()) ? dod : null);

                pstmt.addBatch();
                count++;
                if (count % 1000 == 0)
                    pstmt.executeBatch();
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " Patients.");
        } catch (Exception e) {
            System.err.println("Error importing Patients: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }

    private static void importAdmissions(Connection conn) {
        String sql = "INSERT OR IGNORE INTO Admission (admission_id, patient_id, admission_time, discharge_time, time_of_death, type, admission_location, discharge_location) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        Path path = BASE_PATH.resolve("ADMISSIONS/ADMISSIONS_sorted.csv");
        System.out.println("Importing Admissions from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            int skipped = 0;
            for (CSVRecord record : csvParser) {
                String pidStr = record.get("SUBJECT_ID");
                if (pidStr == null || pidStr.isEmpty()) {
                    skipped++;
                    continue;
                }

                int pid = Integer.parseInt(pidStr.trim());
                if (!validPatientIds.contains(pid)) {
                    skipped++;
                    continue;
                }

                String aidStr = record.get("HADM_ID");
                if (aidStr == null || aidStr.isEmpty()) {
                    skipped++;
                    continue;
                }

                int aid = Integer.parseInt(aidStr.trim());
                validAdmissionIds.add(aid);

                pstmt.setInt(1, aid);
                pstmt.setInt(2, pid);
                pstmt.setString(3, record.get("ADMITTIME"));
                pstmt.setString(4, record.get("DISCHTIME"));
                String deathtime = record.get("DEATHTIME");
                pstmt.setString(5, (deathtime != null && !deathtime.isEmpty()) ? deathtime : null);
                pstmt.setString(6, record.get("ADMISSION_TYPE"));
                pstmt.setString(7, record.get("ADMISSION_LOCATION"));
                pstmt.setString(8, record.get("DISCHARGE_LOCATION"));

                pstmt.addBatch();
                count++;
                if (count % 1000 == 0)
                    pstmt.executeBatch();
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " Admissions. Skipped " + skipped + ".");
        } catch (Exception e) {
            System.err.println("Error importing Admissions: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }

    private static void importICD(Connection conn) {
        String sql = "INSERT OR IGNORE INTO ICD (icd9_code, short_title, long_title) VALUES (?, ?, ?)";
        Path path = BASE_PATH.resolve("D_ICD_DIAGNOSES/D_ICD_DIAGNOSES.csv");
        System.out.println("Importing ICD from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            for (CSVRecord record : csvParser) {
                String code = record.get("ICD9_CODE");
                validIcdCodes.add(code);

                pstmt.setString(1, code);
                pstmt.setString(2, record.get("SHORT_TITLE"));
                pstmt.setString(3, record.get("LONG_TITLE"));

                pstmt.addBatch();
                count++;
                if (count % 1000 == 0)
                    pstmt.executeBatch();
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " ICD codes.");
        } catch (Exception e) {
            System.err.println("Error importing ICD: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }

    private static void importICU_CCU(Connection conn) {
        String sql = "INSERT OR IGNORE INTO ICU_CCU (icu_id, admission_id, patient_id, in_time, out_time, entry_time, exit_time, first_care_unit, last_care_unit, first_ward, last_ward) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        Path path = BASE_PATH.resolve("ICUSTAYS/ICUSTAYS_sorted.csv");
        System.out.println("Importing ICU_CCU from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            int skipped = 0;
            for (CSVRecord record : csvParser) {
                try {
                    String pidStr = record.get("SUBJECT_ID");
                    String aidStr = record.get("HADM_ID");

                    if (pidStr == null || aidStr == null) {
                        skipped++;
                        continue;
                    }

                    int pid = Integer.parseInt(pidStr.trim());
                    int aid = Integer.parseInt(aidStr.trim());

                    if (!validPatientIds.contains(pid) || !validAdmissionIds.contains(aid)) {
                        skipped++;
                        continue;
                    }

                    pstmt.setInt(1, Integer.parseInt(record.get("ICUSTAY_ID").trim()));
                    pstmt.setInt(2, aid);
                    pstmt.setInt(3, pid);
                    String inTime = record.get("INTIME");
                    String outTime = record.get("OUTTIME");
                    pstmt.setString(4, inTime);
                    pstmt.setString(5, outTime);
                    pstmt.setString(6, inTime); // entry_time
                    pstmt.setString(7, outTime); // exit_time
                    pstmt.setString(8, record.get("FIRST_CAREUNIT"));
                    pstmt.setString(9, record.get("LAST_CAREUNIT"));

                    String fw = record.get("FIRST_WARDID");
                    if (fw != null && !fw.isEmpty())
                        pstmt.setInt(10, Integer.parseInt(fw));
                    else
                        pstmt.setNull(10, Types.INTEGER);

                    String lw = record.get("LAST_WARDID");
                    if (lw != null && !lw.isEmpty())
                        pstmt.setInt(11, Integer.parseInt(lw));
                    else
                        pstmt.setNull(11, Types.INTEGER);

                    pstmt.addBatch();
                    count++;
                    if (count % 1000 == 0)
                        pstmt.executeBatch();
                } catch (NumberFormatException e) {
                    skipped++;
                }
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " ICU stays. Skipped " + skipped + ".");
        } catch (Exception e) {
            System.err.println("Error importing ICU_CCU: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }

    private static void importClinicalNotes(Connection conn) {
        String sql = "INSERT OR IGNORE INTO ClinicalNotes (note_id, patient_id, admission_id, chart_date, chart_time, store_time, category, description, is_error, text, physician) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        Path path = BASE_PATH.resolve("NOTEEVENTS/NOTEEVENTS_sorted.csv");
        System.out.println("Importing ClinicalNotes from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            int skipped = 0;
            for (CSVRecord record : csvParser) {
                try {
                    String pidStr = record.get("SUBJECT_ID");
                    if (pidStr == null || pidStr.isEmpty()) {
                        skipped++;
                        continue;
                    }
                    int pid = Integer.parseInt(pidStr.trim());
                    if (!validPatientIds.contains(pid)) {
                        skipped++;
                        continue;
                    }

                    String aidStr = record.get("HADM_ID");
                    Integer aid = null;
                    if (aidStr != null && !aidStr.isEmpty()) {
                        // Handle potential float format if any
                        if (aidStr.contains(".")) {
                            aidStr = aidStr.substring(0, aidStr.indexOf('.'));
                        }
                        aid = Integer.parseInt(aidStr.trim());
                        if (!validAdmissionIds.contains(aid)) {
                            skipped++;
                            continue;
                        }
                    }

                    pstmt.setInt(1, Integer.parseInt(record.get("ROW_ID").trim()));
                    pstmt.setInt(2, pid);
                    if (aid != null)
                        pstmt.setInt(3, aid);
                    else
                        pstmt.setNull(3, Types.INTEGER);

                    pstmt.setString(4, record.get("CHARTDATE"));
                    pstmt.setString(5, record.get("CHARTTIME"));
                    pstmt.setString(6, record.get("STORETIME"));
                    pstmt.setString(7, record.get("CATEGORY"));
                    pstmt.setString(8, record.get("DESCRIPTION"));
                    pstmt.setString(9, record.get("ISERROR"));
                    pstmt.setString(10, record.get("TEXT"));

                    String cgid = record.get("CGID");
                    if (cgid != null && !cgid.isEmpty()) {
                        if (cgid.contains("."))
                            cgid = cgid.substring(0, cgid.indexOf('.'));
                        pstmt.setInt(11, Integer.parseInt(cgid.trim()));
                    } else {
                        pstmt.setNull(11, Types.INTEGER);
                    }

                    pstmt.addBatch();
                    count++;
                    if (count % 1000 == 0)
                        pstmt.executeBatch();
                } catch (NumberFormatException e) {
                    skipped++;
                }
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " ClinicalNotes. Skipped " + skipped + ".");
        } catch (Exception e) {
            System.err.println("Error importing ClinicalNotes: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }

    private static void importDiagnoses(Connection conn) {
        String sql = "INSERT OR IGNORE INTO Diagnosis (admission_id, patient_id, icd9_code, seq_num) VALUES (?, ?, ?, ?)";

        Path path = BASE_PATH.resolve("DIAGNOSES_ICD/DIAGNOSES_ICD_sorted.csv");
        System.out.println("Importing Diagnoses from " + path + "...");

        try (PreparedStatement pstmt = conn.prepareStatement(sql);
                Reader reader = Files.newBufferedReader(path);
                CSVParser csvParser = new CSVParser(reader,
                        CSVFormat.DEFAULT.withFirstRecordAsHeader().withIgnoreSurroundingSpaces())) {

            conn.setAutoCommit(false);
            int count = 0;
            int skipped = 0;

            for (CSVRecord record : csvParser) {
                try {
                    String pidStr = record.get("SUBJECT_ID");
                    String aidStr = record.get("HADM_ID");
                    String code = record.get("ICD9_CODE");

                    if (pidStr == null || aidStr == null || code == null) {
                        skipped++;
                        continue;
                    }

                    int pid = Integer.parseInt(pidStr.trim());
                    int aid = Integer.parseInt(aidStr.trim());

                    if (!validPatientIds.contains(pid) || !validAdmissionIds.contains(aid)) {
                        skipped++;
                        continue;
                    }

                    if (!validIcdCodes.contains(code)) {
                        skipped++;
                        continue;
                    }

                    pstmt.setInt(1, aid);
                    pstmt.setInt(2, pid);
                    pstmt.setString(3, code);

                    String seq = record.get("SEQ_NUM");
                    if (seq != null && !seq.isEmpty()) {
                        try {
                            pstmt.setInt(4, (int) Double.parseDouble(seq));
                        } catch (NumberFormatException e) {
                            pstmt.setNull(4, Types.INTEGER);
                        }
                    } else {
                        pstmt.setNull(4, Types.INTEGER);
                    }

                    pstmt.addBatch();
                    count++;
                    if (count % 1000 == 0)
                        pstmt.executeBatch();
                } catch (NumberFormatException e) {
                    skipped++;
                }
            }
            pstmt.executeBatch();
            conn.commit();
            System.out.println("Imported " + count + " Diagnoses. Skipped " + skipped + ".");
        } catch (Exception e) {
            System.err.println("Error importing Diagnoses: " + e.getMessage());
            try {
                conn.rollback();
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ex) {
                ex.printStackTrace();
            }
        }
    }
}

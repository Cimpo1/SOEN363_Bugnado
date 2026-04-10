import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class ExportToJson {

    private static final String DB_URL = "jdbc:sqlite:mimic_iii.db";
    private static final Path OUTPUT_DIR = Paths.get("nosql-export").toAbsolutePath();
    private static final Path PATIENTS_OUTPUT = OUTPUT_DIR.resolve("patients.json");
    private static final Path ICD_OUTPUT = OUTPUT_DIR.resolve("icd_codes.json");

    public static void main(String[] args) {
        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.INDENT_OUTPUT);

        try (Connection conn = DriverManager.getConnection(DB_URL)) {
            Files.createDirectories(OUTPUT_DIR);

            log("Starting export from SQLite database");
            exportPatients(conn, mapper, PATIENTS_OUTPUT);
            exportIcdCodes(conn, mapper, ICD_OUTPUT);
            log("Export complete: " + PATIENTS_OUTPUT + ", " + ICD_OUTPUT);
        } catch (SQLException | IOException e) {
            System.err.println("Export failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void exportPatients(Connection conn, ObjectMapper mapper, Path outputFile)
            throws SQLException, IOException {
        Instant started = Instant.now();
        log("Exporting patients collection");

        Map<Integer, ObjectNode> patientsById = loadPatients(conn, mapper);
        Map<Long, ObjectNode> admissionsByKey = loadAdmissions(conn, mapper, patientsById);

        attachDiagnoses(conn, mapper, admissionsByKey);
        attachIcuStays(conn, mapper, admissionsByKey);
        attachClinicalNotes(conn, mapper, patientsById, admissionsByKey);

        ArrayNode patients = mapper.createArrayNode();
        for (ObjectNode patientNode : patientsById.values()) {
            patients.add(patientNode);
        }

        mapper.writeValue(outputFile.toFile(), patients);
        log("Wrote " + patients.size() + " patient documents to " + outputFile + " in " + elapsed(started));
    }

    private static void exportIcdCodes(Connection conn, ObjectMapper mapper, Path outputFile)
            throws SQLException, IOException {
        Instant started = Instant.now();
        log("Exporting ICD collection");

        ArrayNode icdCodes = mapper.createArrayNode();
        String sql = "SELECT icd9_code, short_title, long_title FROM ICD ORDER BY icd9_code";

        try (PreparedStatement stmt = conn.prepareStatement(sql); ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                ObjectNode icdNode = mapper.createObjectNode();
                putIfNotNull(icdNode, "icd9_code", rs.getString("icd9_code"));
                putIfNotNull(icdNode, "short_title", rs.getString("short_title"));
                putIfNotNull(icdNode, "long_title", rs.getString("long_title"));
                icdCodes.add(icdNode);
                count++;

                if (count % 5000 == 0) {
                    log("  ICD rows processed: " + count);
                }
            }

            log("  ICD rows processed: " + count);
        }

        mapper.writeValue(outputFile.toFile(), icdCodes);
        log("Wrote " + icdCodes.size() + " ICD documents to " + outputFile + " in " + elapsed(started));
    }

    private static Map<Integer, ObjectNode> loadPatients(Connection conn, ObjectMapper mapper) throws SQLException {
        Map<Integer, ObjectNode> patientsById = new LinkedHashMap<>();
        String sql = "SELECT patient_id, gender, birthday, date_of_death FROM Patient ORDER BY patient_id";

        try (PreparedStatement stmt = conn.prepareStatement(sql);
                ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                int patientId = rs.getInt("patient_id");
                ObjectNode patientNode = mapper.createObjectNode();
                patientNode.put("patient_id", patientId);
                putIfNotNull(patientNode, "gender", rs.getString("gender"));
                putIfNotNull(patientNode, "birthday", rs.getString("birthday"));
                putIfNotNull(patientNode, "date_of_death", rs.getString("date_of_death"));
                patientNode.set("admissions", mapper.createArrayNode());
                patientNode.set("clinicalnotes", mapper.createArrayNode());
                patientsById.put(patientId, patientNode);

                count++;
                if (count % 5000 == 0) {
                    log("  Patients loaded: " + count);
                }
            }
            log("  Patients loaded: " + count);
        }

        return patientsById;
    }

    private static Map<Long, ObjectNode> loadAdmissions(Connection conn, ObjectMapper mapper,
            Map<Integer, ObjectNode> patientsById) throws SQLException {
        Map<Long, ObjectNode> admissionsByKey = new HashMap<>();
        String sql = "SELECT admission_id, patient_id, admission_time, discharge_time, time_of_death, type, admission_location, discharge_location "
                +
                "FROM Admission ORDER BY patient_id, admission_id";

        try (PreparedStatement stmt = conn.prepareStatement(sql);
                ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                int patientId = rs.getInt("patient_id");
                ObjectNode patientNode = patientsById.get(patientId);
                if (patientNode == null) {
                    continue;
                }

                int admissionId = rs.getInt("admission_id");
                ObjectNode admissionNode = mapper.createObjectNode();
                admissionNode.put("admission_id", admissionId);
                admissionNode.put("patient_id", patientId);
                putIfNotNull(admissionNode, "admission_time", rs.getString("admission_time"));
                putIfNotNull(admissionNode, "discharge_time", rs.getString("discharge_time"));
                putIfNotNull(admissionNode, "time_of_death", rs.getString("time_of_death"));
                putIfNotNull(admissionNode, "type", rs.getString("type"));
                putIfNotNull(admissionNode, "admission_location", rs.getString("admission_location"));
                putIfNotNull(admissionNode, "discharge_location", rs.getString("discharge_location"));
                admissionNode.set("diagnoses", mapper.createArrayNode());
                admissionNode.set("icu_stays", mapper.createArrayNode());
                admissionNode.set("clinicalnotes", mapper.createArrayNode());

                ((ArrayNode) patientNode.get("admissions")).add(admissionNode);
                admissionsByKey.put(admissionKey(patientId, admissionId), admissionNode);

                count++;
                if (count % 5000 == 0) {
                    log("  Admissions loaded: " + count);
                }
            }
            log("  Admissions loaded: " + count);
        }

        return admissionsByKey;
    }

    private static void attachDiagnoses(Connection conn, ObjectMapper mapper, Map<Long, ObjectNode> admissionsByKey)
            throws SQLException {
        log("Attaching diagnoses");
        String sql = "SELECT admission_id, patient_id, icd9_code, seq_num FROM Diagnosis ORDER BY patient_id, admission_id, seq_num, icd9_code";

        try (PreparedStatement stmt = conn.prepareStatement(sql);
                ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                int patientId = rs.getInt("patient_id");
                int admissionId = rs.getInt("admission_id");
                ObjectNode admissionNode = admissionsByKey.get(admissionKey(patientId, admissionId));
                if (admissionNode == null) {
                    continue;
                }

                ObjectNode diagnosisNode = mapper.createObjectNode();
                diagnosisNode.put("admission_id", admissionId);
                diagnosisNode.put("patient_id", patientId);
                putIfNotNull(diagnosisNode, "icd9_code", rs.getString("icd9_code"));

                int seqNum = rs.getInt("seq_num");
                if (rs.wasNull()) {
                    diagnosisNode.putNull("seq_num");
                } else {
                    diagnosisNode.put("seq_num", seqNum);
                }

                ((ArrayNode) admissionNode.get("diagnoses")).add(diagnosisNode);
                count++;

                if (count % 10000 == 0) {
                    log("  Diagnoses attached: " + count);
                }
            }
            log("  Diagnoses attached: " + count);
        }
    }

    private static void attachIcuStays(Connection conn, ObjectMapper mapper, Map<Long, ObjectNode> admissionsByKey)
            throws SQLException {
        log("Attaching ICU stays");
        String sql = "SELECT icu_id, admission_id, patient_id, in_time, out_time, entry_time, exit_time, first_care_unit, last_care_unit, first_ward, last_ward "
                +
                "FROM ICU_CCU ORDER BY patient_id, admission_id, in_time, icu_id";

        try (PreparedStatement stmt = conn.prepareStatement(sql);
                ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                int patientId = rs.getInt("patient_id");
                int admissionId = rs.getInt("admission_id");
                ObjectNode admissionNode = admissionsByKey.get(admissionKey(patientId, admissionId));
                if (admissionNode == null) {
                    continue;
                }

                ObjectNode icuNode = mapper.createObjectNode();
                icuNode.put("icu_id", rs.getInt("icu_id"));
                icuNode.put("admission_id", admissionId);
                icuNode.put("patient_id", patientId);
                putIfNotNull(icuNode, "in_time", rs.getString("in_time"));
                putIfNotNull(icuNode, "out_time", rs.getString("out_time"));
                putIfNotNull(icuNode, "entry_time", rs.getString("entry_time"));
                putIfNotNull(icuNode, "exit_time", rs.getString("exit_time"));
                putIfNotNull(icuNode, "first_care_unit", rs.getString("first_care_unit"));
                putIfNotNull(icuNode, "last_care_unit", rs.getString("last_care_unit"));

                int firstWard = rs.getInt("first_ward");
                if (rs.wasNull()) {
                    icuNode.putNull("first_ward");
                } else {
                    icuNode.put("first_ward", firstWard);
                }

                int lastWard = rs.getInt("last_ward");
                if (rs.wasNull()) {
                    icuNode.putNull("last_ward");
                } else {
                    icuNode.put("last_ward", lastWard);
                }

                ((ArrayNode) admissionNode.get("icu_stays")).add(icuNode);
                count++;

                if (count % 10000 == 0) {
                    log("  ICU stays attached: " + count);
                }
            }
            log("  ICU stays attached: " + count);
        }
    }

    private static void attachClinicalNotes(Connection conn, ObjectMapper mapper, Map<Integer, ObjectNode> patientsById,
            Map<Long, ObjectNode> admissionsByKey) throws SQLException {
        log("Attaching clinical notes");
        String sql = "SELECT note_id, patient_id, admission_id, chart_date, chart_time, store_time, category, description, is_error, text, physician "
                +
                "FROM ClinicalNotes ORDER BY patient_id, CASE WHEN admission_id IS NULL THEN 1 ELSE 0 END, admission_id, chart_date, chart_time, note_id";

        try (PreparedStatement stmt = conn.prepareStatement(sql);
                ResultSet rs = stmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                int patientId = rs.getInt("patient_id");
                ObjectNode patientNode = patientsById.get(patientId);
                if (patientNode == null) {
                    continue;
                }

                ObjectNode noteNode = mapper.createObjectNode();
                noteNode.put("note_id", rs.getInt("note_id"));
                noteNode.put("patient_id", patientId);

                int admissionId = rs.getInt("admission_id");
                boolean hasAdmission = !rs.wasNull();
                if (hasAdmission) {
                    noteNode.put("admission_id", admissionId);
                } else {
                    noteNode.putNull("admission_id");
                }

                putIfNotNull(noteNode, "chart_date", rs.getString("chart_date"));
                putIfNotNull(noteNode, "chart_time", rs.getString("chart_time"));
                putIfNotNull(noteNode, "store_time", rs.getString("store_time"));
                putIfNotNull(noteNode, "category", rs.getString("category"));
                putIfNotNull(noteNode, "description", rs.getString("description"));
                putIfNotNull(noteNode, "is_error", rs.getString("is_error"));
                putIfNotNull(noteNode, "text", rs.getString("text"));

                int physician = rs.getInt("physician");
                if (rs.wasNull()) {
                    noteNode.putNull("physician");
                } else {
                    noteNode.put("physician", physician);
                }

                if (hasAdmission) {
                    ObjectNode admissionNode = admissionsByKey.get(admissionKey(patientId, admissionId));
                    if (admissionNode != null) {
                        ((ArrayNode) admissionNode.get("clinicalnotes")).add(noteNode);
                    }
                } else {
                    ((ArrayNode) patientNode.get("clinicalnotes")).add(noteNode);
                }

                count++;
                if (count % 10000 == 0) {
                    log("  Clinical notes attached: " + count);
                }
            }
            log("  Clinical notes attached: " + count);
        }
    }

    private static void putIfNotNull(ObjectNode node, String fieldName, String value) {
        if (value == null || value.trim().isEmpty()) {
            node.putNull(fieldName);
        } else {
            node.put(fieldName, value);
        }
    }

    private static long admissionKey(int patientId, int admissionId) {
        return (((long) patientId) << 32) ^ (admissionId & 0xffffffffL);
    }

    private static void log(String message) {
        System.out.println("[ExportToJson] " + message);
    }

    private static String elapsed(Instant started) {
        Duration duration = Duration.between(started, Instant.now());
        long seconds = duration.getSeconds();
        long minutes = seconds / 60;
        long remainingSeconds = seconds % 60;
        if (minutes > 0) {
            return minutes + "m " + remainingSeconds + "s";
        }
        return remainingSeconds + "s";
    }
}
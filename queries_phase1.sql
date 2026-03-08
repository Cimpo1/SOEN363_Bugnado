-- 1) List all patients admitted to ICU where first and last care unit are both MICU.
-- This query uses only the ICU_CCU table because both required fields (first_care_unit and last_care_unit)
-- are stored there. It filters rows to keep only ICU stays where both values are "MICU". DISTINCT is used so
-- the same patient/admission/ICU stay combination is not repeated.
SELECT DISTINCT i.patient_id,
       i.admission_id,
       i.icu_id
FROM ICU_CCU i
WHERE i.first_care_unit = 'MICU'
  AND i.last_care_unit = 'MICU';

-- 2) Find all patients who had more than 3 hospital admissions in total.
-- This query uses the Admission table because each row represents one hospital admission. It groups rows by
-- patient_id and counts how many admissions each patient has. The HAVING clause keeps only patients with more
-- than 3 admissions, and the results are ordered from highest count to lowest.
SELECT a.patient_id,
       COUNT(*) AS admission_count
FROM Admission a
GROUP BY a.patient_id
HAVING COUNT(*) > 3
ORDER BY admission_count DESC, a.patient_id;

-- 3) Retrieve patient IDs and admission dates of patients discharged without procedures.
-- "Procedures" approximated via procedure/surgery keywords in clinical notes.
-- This query starts from Admission, then checks ClinicalNotes for the same admission_id. Because the request is
-- "without procedures," it uses NOT EXISTS to remove admissions that have notes mentioning procedure/surgery terms
-- in category or description. The remaining admissions are sorted by admission_time.
SELECT a.patient_id,
       a.admission_id,
       a.admission_time,
       a.discharge_time
FROM Admission a
WHERE NOT EXISTS (
    SELECT *
    FROM ClinicalNotes n
    WHERE n.admission_id = a.admission_id
      AND (
          lower(n.category) LIKE '%procedure%'
          OR lower(n.description) LIKE '%procedure%'
          OR lower(n.category) LIKE '%surg%'
          OR lower(n.description) LIKE '%surg%'
      )
)
ORDER BY a.admission_time;

-- 4) List all patients who had both radiology exams and surgery in the same admission.
-- This query uses ClinicalNotes and groups by patient_id and admission_id so each group represents one encounter.
-- Inside each group, boolean conditions count whether radiology terms and surgery terms both appear. The HAVING
-- clause keeps only admissions where both conditions are present, then orders results by patient and admission.
SELECT n.patient_id,
       n.admission_id
FROM ClinicalNotes n
GROUP BY n.patient_id, n.admission_id
HAVING SUM((lower(n.category) LIKE '%radiology%') OR (lower(n.description) LIKE '%radiology%')) > 0
   AND SUM((lower(n.category) LIKE '%surg%') OR (lower(n.description) LIKE '%surg%')) > 0
ORDER BY n.patient_id, n.admission_id;

-- 5) Find all ICU stays that lasted more than 7 days and associated patient IDs.
-- This query uses ICU_CCU because ICU admission and discharge times are in that table. It computes ICU length of
-- stay from in_time and out_time using epoch seconds, converts to days, and filters to stays longer than 7 days.
-- The calculated length is rounded for display and sorted from longest to shortest.
SELECT i.icu_id,
       i.patient_id,
       i.admission_id,
       i.first_care_unit,
       i.in_time,
       i.out_time,
       ROUND((strftime('%s', i.out_time) - strftime('%s', i.in_time)) / 86400.0, 2) AS icu_los_days
FROM ICU_CCU i
WHERE i.in_time IS NOT NULL
  AND i.out_time IS NOT NULL
  AND ((strftime('%s', i.out_time) - strftime('%s', i.in_time)) / 86400.0) > 7
ORDER BY icu_los_days DESC;

-- 6) Count the number of admissions for each patient.
-- This query uses Admission and groups records by patient_id to count total admissions per patient. It returns
-- one row per patient with their admission count, then orders by highest count first.
SELECT a.patient_id,
       COUNT(*) AS admission_count
FROM Admission a
GROUP BY a.patient_id
ORDER BY admission_count DESC, a.patient_id;

-- 7) List all patients admitted via emergency department with at least one ICU stay.
-- This query connects Admission to ICU_CCU using admission_id so only admissions that have an ICU stay remain.
-- It then filters to admissions whose admission_location contains "emergency". DISTINCT removes duplicates from
-- one-to-many ICU matches, and results are sorted by patient_id and admission_time.
SELECT DISTINCT a.patient_id,
       a.admission_id,
       a.admission_time,
       a.admission_location
FROM Admission a
JOIN ICU_CCU i
  ON i.admission_id = a.admission_id
WHERE lower(a.admission_location) LIKE '%emergency%'
ORDER BY a.patient_id, a.admission_time;

-- 8) Retrieve the most common diagnosis (ICD code) in ICU admissions.
-- This query connects Diagnosis to ICU_CCU by admission_id to keep only diagnoses from ICU admissions. It also
-- joins ICD to include the diagnosis title for each code. After grouping by code/title, it counts occurrences,
-- orders by frequency descending, and returns the top row as the most common diagnosis.
SELECT d.icd9_code,
       icd.short_title,
       COUNT(*) AS diagnosis_count
FROM Diagnosis d
JOIN ICU_CCU i
  ON i.admission_id = d.admission_id
LEFT JOIN ICD icd
  ON icd.icd9_code = d.icd9_code
GROUP BY d.icd9_code, icd.short_title
ORDER BY diagnosis_count DESC
LIMIT 1;

-- 9) Find the average ICU length of stay for each ICU type.
-- This query uses ICU_CCU and computes each stay length from in_time/out_time in days. It groups by
-- first_care_unit so each ICU type (e.g., MICU/SICU/CCU) has one average value. The average is rounded and
-- sorted from largest to smallest.
SELECT i.first_care_unit AS icu_type,
       ROUND(AVG((strftime('%s', i.out_time) - strftime('%s', i.in_time)) / 86400.0), 2) AS avg_icu_los_days
FROM ICU_CCU i
WHERE i.in_time IS NOT NULL
  AND i.out_time IS NOT NULL
GROUP BY i.first_care_unit
ORDER BY avg_icu_los_days DESC;

-- 10) List patients who had surgery before ICU admission in the same admission.
-- Surgery approximated via surgery keyword in notes and note chart time/date.
-- This query connects ICU_CCU and ClinicalNotes on both admission_id and patient_id so note events are matched
-- to the same patient encounter. It keeps notes that mention surgery and compares note time (chart_time, or
-- chart_date if chart_time is missing) against ICU in_time to keep only surgery-before-ICU cases. DISTINCT
-- removes duplicates, and the result is ordered by patient_id and admission_id.
SELECT DISTINCT i.patient_id,
       i.admission_id,
       i.icu_id,
       i.in_time AS icu_in_time
FROM ICU_CCU i
JOIN ClinicalNotes n
  ON n.admission_id = i.admission_id
 AND n.patient_id = i.patient_id
WHERE (lower(n.category) LIKE '%surg%'
    OR lower(n.description) LIKE '%surg%')
  AND (n.chart_time IS NOT NULL OR n.chart_date IS NOT NULL)
  AND i.in_time IS NOT NULL
  AND (
      (n.chart_time IS NOT NULL AND strftime('%s', n.chart_time) < strftime('%s', i.in_time))
      OR
      (n.chart_time IS NULL AND n.chart_date IS NOT NULL AND strftime('%s', n.chart_date) < strftime('%s', i.in_time))
  )
ORDER BY i.patient_id, i.admission_id;

-- 11. Retrieve the names of patients and the number of radiology exams they had
-- during all admissions.
-- This query uses Patient and ClinicalNotes joined on patient_id. Since this schema does not store
-- first/last names, patient_id is used as the patient identifier. It counts radiology-related notes
-- across all admissions for each patient.
SELECT p.patient_id,
       COUNT(n.note_id) AS radiology_exam_count
FROM Patient p
JOIN ClinicalNotes n
  ON n.patient_id = p.patient_id
WHERE lower(n.category) LIKE '%radiology%'
   OR lower(n.description) LIKE '%radiology%'
GROUP BY p.patient_id
ORDER BY radiology_exam_count DESC, p.patient_id;

-- 12. Find patients who had discharge summaries containing the keyword “recovery”.
-- This query joins Patient and ClinicalNotes on patient_id, then filters for discharge-summary
-- notes whose text contains the keyword "recovery". DISTINCT returns each patient only once.
SELECT DISTINCT p.patient_id
FROM Patient p
JOIN ClinicalNotes n
  ON n.patient_id = p.patient_id
WHERE lower(n.category) LIKE '%discharge%'
  AND lower(n.text) LIKE '%recovery%';

-- 13. List all admissions where the patient had no ICU/CCU stay but had radiology
-- exams performed.
-- This query joins Admission to ClinicalNotes for radiology-related notes and uses NOT EXISTS
-- to ensure the admission has no ICU/CCU row in ICU_CCU.
SELECT a.admission_id,
       a.patient_id,
       a.admission_time,
       a.discharge_time
FROM Admission a
JOIN ClinicalNotes n
  ON n.admission_id = a.admission_id
WHERE (lower(n.category) LIKE '%radiology%' OR lower(n.description) LIKE '%radiology%')
  AND NOT EXISTS (
      SELECT *
      FROM ICU_CCU i
      WHERE i.admission_id = a.admission_id
  )
ORDER BY a.patient_id, a.admission_time;

-- 14. Retrieve the patients with the longest hospital stay (admission to discharge).
-- julianday(discharge_time) - julianday(admission_time) calculates the hospital stay length in days.
-- The subquery finds the maximum stay length across all admissions.
-- The outer query returns the patient(s) whose stay equals that maximum.
SELECT p.patient_id,
       a.admission_id,
       a.admission_time,
       a.discharge_time,
       (julianday(a.discharge_time) - julianday(a.admission_time)) AS stay_length
FROM Patient p
JOIN Admission a ON p.patient_id = a.patient_id
WHERE (julianday(a.discharge_time) - julianday(a.admission_time)) = (
    SELECT MAX(julianday(discharge_time) - julianday(admission_time))
    FROM Admission
);

-- 15. Count the total number of ICU transfers for each patient.
-- This query counts ICU_CCU rows per patient_id, treating each row as one ICU transfer/stay event.
SELECT patient_id,
       COUNT(*) AS total_icu_transfers
FROM ICU_CCU
GROUP BY patient_id
ORDER BY total_icu_transfers DESC, patient_id;

-- 16. List patients who were admitted to multiple ICU types during the same admission.
-- This query examines ICU_CCU rows per patient admission and counts distinct care-unit types seen
-- (from both first_care_unit and last_care_unit). Admissions with more than one type are returned.
WITH unit_rows AS (
    SELECT patient_id, admission_id, first_care_unit AS care_unit
    FROM ICU_CCU
    WHERE first_care_unit IS NOT NULL
    UNION ALL
    SELECT patient_id, admission_id, last_care_unit AS care_unit
    FROM ICU_CCU
    WHERE last_care_unit IS NOT NULL
)
SELECT u.patient_id,
       u.admission_id
FROM unit_rows u
GROUP BY u.patient_id, u.admission_id
HAVING COUNT(DISTINCT u.care_unit) > 1
ORDER BY u.patient_id, u.admission_id;

-- 17. Find all patients who had more than one diagnosis coded during a single admission.
-- This query groups Diagnosis rows by patient_id and admission_id and counts distinct ICD-9 codes.
-- It keeps admissions where more than one distinct diagnosis code was assigned.
SELECT d.patient_id,
       d.admission_id,
       COUNT(DISTINCT d.icd9_code) AS distinct_diagnosis_count
FROM Diagnosis d
GROUP BY d.patient_id, d.admission_id
HAVING COUNT(DISTINCT d.icd9_code) > 1
ORDER BY d.patient_id, d.admission_id;

-- 18. Retrieve the latest clinical note for each patient.
-- This query joins Patient and ClinicalNotes, then keeps only notes whose timestamp matches
-- the maximum timestamp for that patient.
SELECT cn.note_id,
       cn.patient_id,
       cn.admission_id,
       cn.chart_date,
       cn.chart_time,
       cn.store_time,
       cn.category,
       cn.description,
       cn.is_error,
       cn.text,
       cn.physician
FROM ClinicalNotes cn
WHERE cn.chart_date = (
    SELECT MAX(cn2.chart_date)
    FROM ClinicalNotes cn2
    WHERE cn2.patient_id = cn.patient_id
)
AND cn.chart_time = (
    SELECT MAX(cn3.chart_time)
    FROM ClinicalNotes cn3
    WHERE cn3.patient_id = cn.patient_id
      AND cn3.chart_date = cn.chart_date
);

-- 19. List all admissions where the patient died during the stay.
-- This query uses Admission and filters to rows where time_of_death is recorded.
SELECT a.admission_id,
       a.patient_id,
       a.admission_time,
       a.discharge_time,
       a.time_of_death
FROM Admission a
WHERE a.time_of_death IS NOT NULL
ORDER BY a.patient_id, a.admission_time;

-- 20. Find all patients who had surgery and radiology exams on the same day.
-- This query self-joins ClinicalNotes within the same patient admission: one note side for surgery,
-- one note side for radiology. It keeps pairs where chart_date is the same.
SELECT DISTINCT n1.patient_id,
       n1.admission_id
FROM ClinicalNotes n1
JOIN ClinicalNotes n2
  ON n2.patient_id = n1.patient_id
 AND n2.admission_id = n1.admission_id
WHERE (lower(n1.category) LIKE '%surg%' OR lower(n1.description) LIKE '%surg%')
  AND (lower(n2.category) LIKE '%radiology%' OR lower(n2.description) LIKE '%radiology%')
  AND n1.chart_date IS NOT NULL
  AND n2.chart_date IS NOT NULL
  AND DATE(n1.chart_date) = DATE(n2.chart_date)
ORDER BY n1.patient_id, n1.admission_id;
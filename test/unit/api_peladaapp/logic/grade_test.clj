(ns api-peladaapp.logic.grade-test
  (:require
   [api-peladaapp.logic.grade :as grade.logic]
   [clojure.test :refer [deftest is testing]]))

(deftest test-performance-from-stars
  (testing "Defaults stars to 3.0 when nil"
    (is (= 7.0 (grade.logic/performance-from-stars nil))))

  (testing "x <= 1.0 returns 1.0"
    (is (= 1.0 (grade.logic/performance-from-stars 0.5)))
    (is (= 1.0 (grade.logic/performance-from-stars 1.0))))

  (testing "1.0 < x <= 2.0 uses linear interpolation"
    (is (= 2.5 (grade.logic/performance-from-stars 1.5)))
    (is (= 4.0 (grade.logic/performance-from-stars 2.0))))

  (testing "2.0 < x <= 3.0 uses linear interpolation"
    (is (= 5.5 (grade.logic/performance-from-stars 2.5)))
    (is (= 7.0 (grade.logic/performance-from-stars 3.0))))

  (testing "3.0 < x <= 4.0 uses linear interpolation"
    (is (= 8.0 (grade.logic/performance-from-stars 3.5)))
    (is (= 9.0 (grade.logic/performance-from-stars 4.0))))

  (testing "4.0 < x <= 5.0 uses linear interpolation"
    (is (= 9.5 (grade.logic/performance-from-stars 4.5)))
    (is (= 10.0 (grade.logic/performance-from-stars 5.0))))

  (testing "x > 5.0 returns 10.0 (else branch)"
    (is (= 10.0 (grade.logic/performance-from-stars 5.5)))))

(deftest test-calculate-new-grade
  (testing "Defaults old-grade to 5.0 when nil"
    ;; Using default k = 0.1, max-delta = 0.35
    ;; 5.0 * 0.9 + 8.0 * 0.1 = 4.5 + 0.8 = 5.3 (delta +0.3, within 0.35)
    (is (= 5.3 (grade.logic/calculate-new-grade nil 8.0))))

  (testing "Uses current old-grade and k default when old-grade is provided"
    ;; 6.0 * 0.9 + 8.0 * 0.1 = 5.4 + 0.8 = 6.2 (delta +0.2, within 0.35)
    (is (= 6.2 (grade.logic/calculate-new-grade 6.0 8.0))))

  (testing "Clamps negative outlier drop to max-delta (0.35)"
    ;; 7.0 * 0.9 + 1.0 * 0.1 = 6.4 (delta -0.6 -> clamped to -0.35 => 6.65)
    (is (= 6.65 (grade.logic/calculate-new-grade 7.0 1.0))))

  (testing "Clamps positive outlier spike to max-delta (0.35)"
    ;; 5.0 * 0.9 + 10.0 * 0.1 = 5.5 (delta +0.5 -> clamped to +0.35 => 5.35)
    (is (= 5.35 (grade.logic/calculate-new-grade 5.0 10.0))))

  (testing "Clamps grade within [1.0, 10.0]"
    (is (= 1.0 (grade.logic/calculate-new-grade 1.0 1.0)))
    (is (= 10.0 (grade.logic/calculate-new-grade 10.0 10.0))))

  (testing "Uses custom k and max-delta when provided"
    ;; 6.0 * (1 - 0.5) + 8.0 * 0.5 = 7.0
    (is (= 7.0 (grade.logic/calculate-new-grade 6.0 8.0 0.5 1.0)))
    ;; With default max-delta (0.35), 6.0 + 1.0 is clamped to 6.35
    (is (= 6.35 (grade.logic/calculate-new-grade 6.0 8.0 0.5)))))

(deftest test-sufficient-votes-for-grade-update
  (testing "Requires at least 2 votes to update grade"
    (is (false? (grade.logic/sufficient-votes-for-grade-update? nil)))
    (is (false? (grade.logic/sufficient-votes-for-grade-update? 0)))
    (is (false? (grade.logic/sufficient-votes-for-grade-update? 1)))
    (is (true? (grade.logic/sufficient-votes-for-grade-update? 2)))
    (is (true? (grade.logic/sufficient-votes-for-grade-update? 5)))))

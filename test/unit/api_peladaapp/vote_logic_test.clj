(ns api-peladaapp.vote-logic-test
  (:require
   [api-peladaapp.logic.vote :as vote.logic]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Duration Instant]))

(deftest test-validate-vote
  (let [uuid-1 (parse-uuid "00000000-0000-0000-0000-000000000001")
        uuid-2 (parse-uuid "00000000-0000-0000-0000-000000000002")]
    (testing "Valid vote should pass"
      (let [vote {:voter-id uuid-1 :target-id uuid-2 :stars 4}]
        (is (= vote (vote.logic/validate-vote vote)))))

    (testing "Self vote should throw"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Self vote not allowed"
                            (vote.logic/validate-vote {:voter-id uuid-1 :target-id uuid-1 :stars 5}))))

    (testing "Invalid stars should throw"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid vote stars"
                            (vote.logic/validate-vote {:voter-id uuid-1 :target-id uuid-2 :stars 6})))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid vote stars"
                            (vote.logic/validate-vote {:voter-id uuid-1 :target-id uuid-2 :stars 0}))))))

(deftest test-validate-voting-eligibility
  (testing "Open pelada should throw"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Pelada must be closed to vote"
                          (vote.logic/validate-voting-eligibility {:status "open"}))))

  (testing "Closed pelada with no closed_at should throw"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Pelada has no closed_at timestamp"
                          (vote.logic/validate-voting-eligibility {:status "closed"}))))

  (testing "Closed pelada within 24h window should pass"
    (let [now (Instant/now)
          two-hours-ago (.minus now (Duration/ofHours 2))
          pelada {:status "closed" :closed-at two-hours-ago}]
      (is (= pelada (vote.logic/validate-voting-eligibility pelada)))))

  (testing "Closed pelada after 24h window should throw"
    (let [now (Instant/now)
          twenty-five-hours-ago (.minus now (Duration/ofHours 25))
          pelada {:status "closed" :closed-at twenty-five-hours-ago}]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Voting window closed"
                            (vote.logic/validate-voting-eligibility pelada))))))

(deftest test-voting-open?
  (testing "Open pelada should return false"
    (is (false? (vote.logic/voting-open? {:status "open"}))))

  (testing "Closed pelada within window should return true"
    (let [now (Instant/now)
          two-hours-ago (.minus now (Duration/ofHours 2))
          pelada {:status "closed" :closed-at two-hours-ago}]
      (is (true? (vote.logic/voting-open? pelada)))))

  (testing "Closed pelada after window should return false"
    (let [now (Instant/now)
          twenty-five-hours-ago (.minus now (Duration/ofHours 25))
          pelada {:status "closed" :closed-at twenty-five-hours-ago}]
      (is (false? (vote.logic/voting-open? pelada))))))

(deftest test-ensure-same-team
  (let [team-1 (parse-uuid "00000000-0000-0000-0000-000000000001")
        team-2 (parse-uuid "00000000-0000-0000-0000-000000000002")]
    (testing "Same team should not throw"
      (is (nil? (vote.logic/ensure-same-team team-1 team-1))))

    (testing "Different team should throw"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Target player is not in voter's team"
                            (vote.logic/ensure-same-team team-1 team-2))))

    (testing "Nil voter-team (e.g. global/fixed gk) should not throw"
      (is (nil? (vote.logic/ensure-same-team nil team-2))))))

(deftest test-calculate-player-average-stars
  (let [v1 (parse-uuid "00000000-0000-0000-0000-000000000001")
        v2 (parse-uuid "00000000-0000-0000-0000-000000000002")
        v3 (parse-uuid "00000000-0000-0000-0000-000000000003")
        v4 (parse-uuid "00000000-0000-0000-0000-000000000004")]
    (testing "Returns nil when there are 0, 1, or 2 votes"
      (is (nil? (vote.logic/calculate-player-average-stars [])))
      (is (nil? (vote.logic/calculate-player-average-stars [{:voter-id v1 :stars 5}])))
      (is (nil? (vote.logic/calculate-player-average-stars [{:voter-id v1 :stars 5}
                                                            {:voter-id v2 :stars 3}]))))

    (testing "Counts distinct voters rather than total rows"
      (is (nil? (vote.logic/calculate-player-average-stars [{:voter-id v1 :stars 5}
                                                            {:voter-id v1 :stars 4}
                                                            {:voter-id v2 :stars 3}]))))

    (testing "Returns average when at least 3 distinct voters evaluated the player"
      (is (= 4.0 (vote.logic/calculate-player-average-stars [{:voter-id v1 :stars 5}
                                                             {:voter-id v2 :stars 4}
                                                             {:voter-id v3 :stars 3}])))
      (is (= 4.25 (vote.logic/calculate-player-average-stars [{:voter-id v1 :stars 5}
                                                              {:voter-id v2 :stars 4}
                                                              {:voter-id v3 :stars 3}
                                                              {:voter-id v4 :stars 5}]))))))

(deftest test-rank-players-by-average-stars
  (testing "Places players with visible average-stars first descending, then nil players"
    (let [players [{:name "NoVotes" :average-stars nil}
                   {:name "Second" :average-stars 3.5}
                   {:name "First" :average-stars 4.5}
                   {:name "AlsoNoVotes" :average-stars nil}]
          ranked (vote.logic/rank-players-by-average-stars players)]
      (is (= ["First" "Second" "AlsoNoVotes" "NoVotes"] (mapv :name ranked))))))

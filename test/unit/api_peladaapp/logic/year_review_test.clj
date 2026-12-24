(ns api-peladaapp.logic.year-review-test
  (:require
   [api-peladaapp.logic.year-review :as review]
   [clojure.test :refer [deftest is testing]]))

(def roster
  [{:team_id "a" :user_id :me} {:team_id "a" :user_id :ana}
   {:team_id "b" :user_id :bia} {:team_id "b" :user_id :caio}])

(defn- match [id sequence home away & {:as extra}]
  (merge {:id id :pelada_id "p1" :scheduled_at "2026-03-01" :sequence sequence
          :home_team_id "a" :away_team_id "b" :home_score home :away_score away}
         extra))

(deftest test-match-squads
  (let [squads (review/match-squads
                [(match 1 1 1 0) (match 2 2 1 0) (match 3 3 1 0)]
                [{:match_id 2 :team_id "a" :user_id :ana} {:match_id 2 :team_id "a" :user_id :caio}
                 {:match_id 3 :team_id "a" :user_id :keeper}]
                roster)]
    (testing "without a lineup the roster played"
      (is (= #{:me :ana} (get squads [1 "a"]))))
    (testing "the lineup of the match wins over the roster"
      (is (= #{:ana :caio} (get squads [2 "a"]))))
    (testing "a lineup of one is a fixed goalkeeper joining the roster"
      (is (= #{:me :ana :keeper} (get squads [3 "a"]))))))

(deftest test-player-matches
  (let [matches [(match 2 2 0 1) (match 1 1 3 1) (match 3 3 2 2) (match 4 4 1 1 :winner_team_id "a")]
        played (review/player-matches :me matches (review/match-squads matches [] roster))]
    (is (= [:win :loss :draw :win] (map :result played))
        "In order, with a knockout decided after a draw counting for its winner")
    (is (= [3 1] ((juxt :goals_for :goals_against) (first played))))
    (is (= #{:ana} (:teammates (first played))))
    (is (= #{:bia :caio} (:opponents (first played))))
    (is (= [:loss :win :draw :loss]
           (map :result (review/player-matches :bia matches (review/match-squads matches [] roster)))))
    (is (empty? (review/player-matches :stranger matches (review/match-squads matches [] roster))))))

(deftest test-longest-run
  (is (= 3 (review/longest-run pos? [1 0 1 1 1 0 1])))
  (is (= 0 (review/longest-run pos? [0 0])))
  (is (= 0 (review/longest-run pos? []))))

(deftest test-decisive-wins
  (let [win (fn [id for against] {:id id :result :win :goals_for for :goals_against against})
        goals (fn [& ids] (map (fn [id] {:match_id id :scorer_id :me}) ids))]
    (is (= 1 (review/decisive-wins :me [(win 1 2 1)] (goals 1))) "Without it, a draw")
    (is (= 0 (review/decisive-wins :me [(win 1 4 1)] (goals 1))) "Still a win without it")
    (is (= 0 (review/decisive-wins :me [(win 1 1 0)] [{:match_id 1 :scorer_id :ana}])))
    (is (= 0 (review/decisive-wins :me [(assoc (win 1 1 1) :result :draw)] (goals 1))))))

(deftest test-rank-of
  (let [totals {:me {:goals 3} :ana {:goals 5} :bia {:goals 3} :caio {:goals 0}}]
    (is (= 2 (review/rank-of :me totals :goals)) "Ties share the place")
    (is (nil? (review/rank-of :caio totals :goals)) "Nobody is ranked for zero goals")))

(deftest test-play-style
  (let [base {:position "Midfielder" :peladas 10 :total-peladas 20 :titles 1 :goals-rank 20
              :assists-rank 20 :players 40 :decisive 0 :goals 2 :assists 2}
        style #(review/play-style (merge base %))]
    (is (= "engine" (style {})))
    (is (= "wall" (style {:position "Goalkeeper" :goals-rank 1})))
    (is (= "scorer" (style {:goals-rank 4})))
    (is (= "playmaker" (style {:assists-rank 1})))
    (is (= "lucky_charm" (style {:titles 4})))
    (is (= "decisive" (style {:decisive 5})))
    (is (= "ever_present" (style {:peladas 19})))
    (is (= "all_rounder" (style {:goals 5 :assists 6})))
    (is (= "sheriff" (style {:position "Defender"})))
    (is (= "engine" (style {:goals-rank nil :assists-rank nil})))))

(deftest test-build
  (testing "a season without a single pelada has nothing to tell"
    (is (= {:year 2026 :has_data false}
           (review/build {:year 2026 :user {:id :me} :entries [{:id "p1" :user nil}]}))))
  (testing "one season"
    (let [entry (fn [id date user]
                  {:id id :scheduled_at (str date "T19:00:00Z") :organization_id "o"
                   :organization_name "Quarta" :user user})
          line (fn [goals assists position score]
                 {:goals goals :assists assists :team_position position :score score
                  :is_mvp (= 10.0 score) :is_garcom false})
          matches (for [n (range 1 7)] (match n n 2 1 :timer_accumulated_ms 600000))
          result (review/build
                  {:year 2026
                   :user {:id :me :position "Striker"}
                   :entries [(entry "p4" "2026-04-08" (line 1 0 2 nil))
                             (entry "p0" "2026-02-01" nil)
                             (entry "p1" "2026-03-01" (line 2 1 1 10.0))
                             (entry "p2" "2026-03-08" (line 0 0 3 6.0))
                             (entry "p3" "2026-04-01" nil)]
                   :main-organization-id "o"
                   :participants [{:user_id :me :pelada_id "p1" :goals 3 :assists 1}
                                  {:user_id :ana :pelada_id "p1" :goals 1 :assists 0}]
                   :matches matches :lineups [] :roster roster
                   :goals [{:match_id 1 :scorer_id :me :assister_id :ana}
                           {:match_id 1 :scorer_id :ana :assister_id :me}
                           {:match_id 2 :scorer_id :me :assister_id nil}]
                   :manual [{:user_id :me :organization_id "o" :goals 4 :assists 2}
                            {:user_id :me :organization_id "other" :goals 5 :assists 0}
                            {:user_id :ana :organization_id "o" :goals 8 :assists 0}]
                   :people {:ana {:name "Ana" :avatar_filename nil}
                            :bia {:name "Bia" :avatar_filename nil}}})]
      (is (= {:peladas 3 :matches 6 :minutes 60 :teammates 1} (:games result)))
      (is (= {:goals 12 :assists 3 :goals_rank 2 :goals_share 43.75 :decisive_wins 2}
             (select-keys (:scoring result) [:goals :assists :goals_rank :goals_share :decisive_wins])))
      (is (= {:pelada_id "p1" :scheduled_at "2026-03-01T19:00:00Z" :goals 2 :assists 1}
             (get-in result [:scoring :best_night])))
      (is (= {:wins 6 :draws 0 :losses 0 :titles 1 :longest_unbeaten 6}
             (dissoc (:results result) :nights)))
      (is (= [1 3 2] (map :position (get-in result [:results :nights]))) "Oldest night first")
      (is (= {:user_id :ana :name "Ana" :given 1 :received 1 :goals 2 :avatar_filename nil}
             (:partner result)))
      (is (= {:user_id :ana :matches 6 :count 6} (select-keys (:lucky_teammate result) [:user_id :matches :count])))
      (is (nil? (:nemesis result)) "Nobody ever beat this player")
      (testing "attendance counts from the first pelada of the player on"
        (is (= {:present 3 :total 4 :longest_streak 2}
               (select-keys (:attendance result) [:present :total :longest_streak])))
        (is (= [0 0 2 1 0 0 0 0 0 0 0 0] (get-in result [:attendance :months]))))
      (is (= {:average 8.0 :mvp_count 1 :by_month [{:month 3 :score 8.0}]}
             (select-keys (:rating result) [:average :mvp_count :by_month]))))))

(ns api-peladaapp.logic.draw-balanced
  (:require
   [api-peladaapp.db.draw-history :as db]
   [api-peladaapp.logic.draw-common :as common]
   [api-peladaapp.logic.draw-gpt :as tactical]
   [api-peladaapp.logic.draw-history :as history]
   [clojure.set :as set]))

(def algorithm-name "balanced")
(def tolerance 0.20)

(defn production
  "Only count field appearances with identifiable sides and a reconciled score."
  [matches lineups events]
  (let [sides (group-by (juxt :match_id :team_id) lineups)
        by-match (group-by :match_id events)
        [games points]
        (reduce (fn [[games points :as acc] {:keys [id home_team_id away_team_id home_score away_score]}]
                  (let [home (set (map :player_id (sides [id home_team_id])))
                        away (set (map :player_id (sides [id away_team_id])))
                        actions (by-match id)]
                    (if (and (seq home) (seq away) (empty? (set/intersection home away))
                             (= (+ (or home_score 0) (or away_score 0))
                                (count (remove #(= "assist" (:event_type %)) actions))))
                      (let [players (set/union home away)]
                        [(merge-with + games (frequencies players))
                         (merge-with + points (frequencies (keep #(when (not= "own_goal" (:event_type %))
                                                                    (players (:player_id %))) actions)))])
                      acc)))
                [{} {}] matches)
        rate (/ (double (reduce + (vals points))) (max 1 (reduce + (vals games))))]
    {:rate rate
     :attack (into {} (map (fn [[id n]] [id (/ (+ (points id 0) (* 10 rate)) (+ n 10))]) games))}))

(defn build-history [org before tx]
  (let [dates (map :id (db/list-closed-peladas org before tx))
        rosters (group-by :pelada_id (db/list-team-rosters org before tx))
        matches (db/list-finished-matches org before tx)
        played (group-by :pelada_id matches)
        unfinished (set (map :pelada_id (db/count-unfinished-matches-by-pelada org before tx)))
        recent (set (take-last 3 dates))]
    (reduce
     (fn [signals date]
       (let [teams (update-vals (group-by :team_id (rosters date)) #(set (map :player_id %)))
             ids (mapcat identity (vals teams))
             games (played date)]
         (if (and (seq games) (>= (count teams) 2) (apply distinct? ids)
                  (every? #(and (teams (:home_team_id %)) (teams (:away_team_id %))) games))
           (let [winner (when-not (unfinished date) (history/champion (keys teams) games))]
             (cond-> (update signals :nights #(merge-with + % (frequencies ids)))
               (recent date) (update :recent into (mapcat common/pairs (vals teams)))
               winner (update :drought
                              (fn [streaks]
                                (reduce (fn [m id] (assoc m id (if ((teams winner) id) 0 (inc (m id 0)))))
                                        streaks ids)))))
           signals)))
     (merge {:nights {} :recent #{} :drought {}}
            (production matches (db/list-match-lineups org before tx) (db/list-production-events org before tx)))
     dates)))

(defn- skill [p k]
  (when (pos? (or (k p) 0)) (double (k p))))

(defn- prepare [players {:keys [attack rate]}]
  (let [avg (fn [k] (common/mean (keep #(skill % k) players)))
        speed (avg :velocity)
        marking (avg :defending)]
    (mapv #(assoc % :attack (get attack (:id %) (or rate 0.0))
                  :velocity (or (skill % :velocity) speed)
                  :defending (or (skill % :defending) marking)) players)))

(defn- profile [team]
  (into {} (map (fn [k] [k (common/team-mean team k)]) [:grade :attack :velocity :defending])))

(defn- display [stats]
  (update-vals stats common/round4))

(defn- square [x] (* x x))

;; One unit of meaningful change per metric. Grades inside the draw tolerance
;; are still shown, but do not count against the overall balance.
(def ^:private steps {:attack 0.01 :defending 0.10 :velocity 0.10 :grade 0.05})
(def ^:private deficits {:attack 0.05 :defending 0.35 :velocity 0.35 :grade tolerance})

(defn- imbalance [profiles]
  ;; RMS distance across all pairs also captures moves between middle teams.
  (Math/sqrt
   (common/mean
    (for [[a b] (common/pairs (keys profiles))]
      (reduce + (for [[k step] steps
                      :let [gap (abs (- (k (profiles a)) (k (profiles b))))
                            excess (if (= k :grade) (max 0.0 (- gap tolerance)) gap)]]
                  (square (/ excess step))))))))

(defn- team-impact [id before after]
  (let [old (before id)
        new (after id)
        others (vals (dissoc after id))
        changes (reduce-kv (fn [m k step]
                             (let [delta (common/round4 (- (k new) (k old)))]
                               (assoc m k (cond (>= delta step) "up"
                                                (<= delta (- step)) "down"
                                                :else "flat"))))
                           {} steps)
        down? #(= "down" (changes %))
        deficit #(common/round4 (- (common/mean (map % others)) (% new)))
        weak (filterv #(>= (deficit %) (deficits %)) (keys deficits))
        weaknesses (filterv down? weak)
        ;; A rating drop alone should not escalate a single skill warning.
        multiple-skills (> (count (remove #{:grade} weaknesses)) 1)
        bottom (every? (fn [k]
                         (and (pos? (deficit k)) (every? #(<= (k new) (k %)) others)))
                       [:attack :defending])
        extreme (and (down? :attack) (>= (deficit :attack) 0.08))]
    {:team_id id :before (display old) :after (display new) :changes changes
     :weakest_both bottom :weaknesses (mapv name weaknesses) :extreme_attack extreme
     :overcorrection (or extreme multiple-skills
                         (and bottom (down? :attack) (down? :defending)))}))

(defn preview [teams incoming outgoing signals]
  (let [prepared (prepare (distinct (cons incoming (mapcat val teams))) signals)
        by-id (into {} (map (juxt :id identity) prepared))
        swap {(:id incoming) outgoing outgoing (:id incoming)}
        summarize (fn [replace-id]
                    (update-vals teams #(profile (map (comp by-id replace-id :id) %))))
        before (summarize identity)
        after (summarize #(get swap % %))
        affected (filter #(some (comp swap :id) (teams %)) (keys teams))
        impacts (mapv #(team-impact % before after) affected)
        delta (common/round4 (- (imbalance after) (imbalance before)))]
    {:teams impacts
     :overall (cond
                (every? #{"flat"} (mapcat (comp vals :changes) impacts)) "neutral"
                (>= delta 1) "worse"
                (<= delta -1) "improved"
                :else "neutral")}))

(defn- search [players n describe]
  ;; Cache team profiles only for this draw. Most swaps leave several teams intact.
  (let [stats (memoize describe)
        score (fn [teams consider-support?]
                (let [rows (mapv stats (filter seq teams))
                      gap (fn [k] (common/spread (keep k rows)))
                     ;; A gap of 0.10 goal contributions is comparable to one skill point.
                      quality (+ (square (* 10 (gap :attack)))
                                 (square (gap :defending)) (square (gap :velocity))
                                 (square (* 0.5 (gap :midfield)))
                                 (* 0.04 (reduce + (map :pairs rows)))
                                 (* -8 (apply min (map :attack rows))))]
                  [(reduce + (map #(abs (dec (:anchors %))) rows))
                   (max 0.0 (- (common/round4 (gap :grade)) tolerance))
                   (apply max (map :short rows))
                   (Math/round (double (* 10 quality)))
                   (if consider-support? (- (reduce + (map :support rows))) 0) quality]))
        ;; Keep the same search space with the drought switch on or off.
        ;; Support only breaks ties within the same tenth of the final cost.
        neutral #(score % false)
        cost #(score % true)
        better? #(neg? (compare %1 %2))
        [base] (->> (range 4)
                    (map #(common/balanced-distribution players n (common/seeded-random %)))
                    (map #(common/hill-climb % neutral better? 24))
                    (sort-by second) first)
        swaps (common/swap-candidates base)
        ;; Bound the quadratic second pass on unusually large boards.
        candidates (if (> (count swaps) 80)
                     (take 80 (sort-by #(neutral (common/apply-swap base %)) swaps))
                     swaps)]
    (first (reduce (fn [[teams best] [a b]]
                     (let [candidate (cond-> (common/apply-swap base a) b (common/apply-swap b))
                           score (cost candidate)]
                       (if (better? score best) [candidate score] [teams best])))
                   [base (cost base)] (concat (map vector candidates) (common/pairs candidates))))))

(defn draw [players names {:keys [history-signals use-history favor-drought]}]
  (let [n (count names)
        squad (prepare (common/strongest-first players) history-signals)
        anchors (set (map :id (take n squad)))
        short (history/short-history-players history-signals (map :id squad) tactical/short-history-threshold)
        streak #(get-in history-signals [:drought (:id %)] 0)
        longest (apply max (map streak squad))
        priority (when (and favor-drought (pos? longest)) (filter #(= longest (streak %)) squad))
        priority-ids (set (map :id priority))
        describe (fn [team]
                   (let [stats (profile team)
                         mids (common/sector-players team common/midfielder)
                         ids (map :id team)]
                     (assoc stats
                            :anchors (count (filter anchors ids))
                            :short (count (filter short ids))
                            :midfield (when (seq mids) (common/team-mean mids :grade))
                            :pairs (if use-history (count (filter (or (:recent history-signals) #{}) (common/pairs ids))) 0)
                            :support (* (count (filter priority-ids ids))
                                        (+ (:grade stats) (* 5 (:attack stats)))))))
        teams (search squad n describe)
        rows (mapv describe (filter seq teams))
        gap (fn [k] (common/round4 (common/spread (keep k rows))))
        mean-grade (common/team-mean squad :grade)]
    {:algorithm algorithm-name
     :teams (mapv (fn [idx team]
                    (assoc (tactical/describe-team {:index idx :team-name (names idx) :players team
                                                    :anchor-ids anchors :short-ids short :sector common/midfielder
                                                    :mean-grade mean-grade})
                           :balance (display (profile team))))
                  (range n) teams)
     :history {:enabled (boolean use-history)}
     :metrics {:squad_mean (common/round2 mean-grade) :team_mean_gap (gap :grade)
               :main_sector common/midfielder :sector_gap (gap :midfield)
               :tolerance tolerance :tolerance_respected (<= (gap :grade) tolerance)
               :anchors_respected (every? #(= 1 (:anchors %)) rows)
               :max_short_history_per_team (apply max (map :short rows))
               :short_history_threshold tactical/short-history-threshold
               :priority (mapv :name priority) :drought (if (seq priority) longest 0)
               :recent_pairs (reduce + (map :pairs rows))
               :attack_gap (gap :attack) :defending_gap (gap :defending) :velocity_gap (gap :velocity)}}))

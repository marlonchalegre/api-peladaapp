(ns api-peladaapp.logic.year-review
  "Pure derivations for a player's year in review. Takes rows already loaded
   from the closed peladas of a season and turns them into the few facts worth
   telling. Keys follow the DB/JSON snake_case convention used by the stats
   endpoints.")

(defn- min-shared-matches
  "Matches two players must share before a win rate says anything. Grows with
   the season, so a couple of lucky nights do not beat a year side by side."
  [played]
  (max 5 (quot (count played) 20)))

(defn- score [value]
  (int (or value 0)))

(defn match-squads
  "Who played each match: `{[match-id team-id] #{user-id}}`. The lineup of the
   match wins over the roster of the pelada, except when it holds a single
   player: that is only a fixed goalkeeper joining the roster."
  [matches lineups roster]
  (let [lineup-by-side (group-by (juxt :match_id :team_id) lineups)
        roster-by-team (group-by :team_id roster)
        user-ids #(into #{} (map :user_id) %)]
    (into {}
          (for [{:keys [id home_team_id away_team_id]} matches
                team-id [home_team_id away_team_id]
                :let [lineup (user-ids (get lineup-by-side [id team-id]))]]
            [[id team-id]
             (if (< 1 (count lineup))
               lineup
               (into lineup (user-ids (get roster-by-team team-id))))]))))

(defn- winning-team
  "Winner of a match, nil on a draw. A knockout decided after a draw keeps the
   winner that was recorded."
  [{:keys [home_team_id away_team_id home_score away_score winner_team_id]}]
  (cond
    (> (score home_score) (score away_score)) home_team_id
    (< (score home_score) (score away_score)) away_team_id
    :else winner_team_id))

(defn player-matches
  "Matches `user-id` played, in the order they happened, with the result seen
   from their side."
  [user-id matches squads]
  (->> matches
       (sort-by (juxt :scheduled_at :sequence))
       (keep (fn [{:keys [id home_team_id away_team_id home_score away_score] :as match}]
               (let [home (get squads [id home_team_id])
                     away (get squads [id away_team_id])
                     home? (contains? home user-id)]
                 (when (or home? (contains? away user-id))
                   (let [team-id (if home? home_team_id away_team_id)
                         winner (winning-team match)]
                     {:id id
                      :pelada_id (:pelada_id match)
                      :timer_accumulated_ms (or (:timer_accumulated_ms match) 0)
                      :team_id team-id
                      :result (cond (nil? winner) :draw
                                    (= winner team-id) :win
                                    :else :loss)
                      :goals_for (score (if home? home_score away_score))
                      :goals_against (score (if home? away_score home_score))
                      :teammates (disj (if home? home away) user-id)
                      :opponents (disj (if home? away home) user-id)})))))
       vec))

(defn longest-run
  "Size of the longest stretch of consecutive items that satisfy `pred`."
  [pred coll]
  (->> coll
       (partition-by (comp boolean pred))
       (filter (comp pred first))
       (map count)
       (reduce max 0)))

(defn longest-drought
  "The longest stretch of `nights` without finishing first, with the day a title
   ended it, nil while it lasts. Between equal stretches, the latest."
  [nights]
  (let [first-place? #(= 1 (:position %))
        runs (partition-by first-place? (sort-by :scheduled_at nights))]
    (some->> (map vector runs (concat (rest runs) [nil]))
             (remove (comp first-place? first first))
             seq
             (sort-by (comp count first))
             last
             ((fn [[dry after]]
                {:peladas (count dry)
                 :from (:scheduled_at (first dry))
                 :to (:scheduled_at (last dry))
                 :ended_at (:scheduled_at (first after))})))))

(defn droughts
  "Longest drought of everyone in the group: `{user-id drought}`. Peladas without
   a final table do not count. `positions` has the final place of each team and
   `dates` the day of each pelada."
  [participants positions dates]
  (->> participants
       (keep (fn [{:keys [user_id pelada_id team_id]}]
               (when-let [position (get positions team_id)]
                 {:user_id user_id :position position :scheduled_at (get dates pelada_id)})))
       (group-by :user_id)
       (keep (fn [[person nights]]
               (when-let [drought (longest-drought nights)] [person drought])))
       (into {})))

(def ^:private list-size 5)

(defn drought-ranking
  "The longest droughts of the group. The player closes the list when they are
   not among the first."
  [user-id by-person]
  (let [ranked (->> by-person
                    (map (fn [[person {:keys [peladas]}]]
                           {:user_id person
                            :peladas peladas
                            :rank (inc (count (filter #(> (:peladas %) peladas) (vals by-person))))}))
                    (sort-by (juxt :rank #(not= user-id (:user_id %)) (comp str :user_id))))
        [top others] (split-at list-size ranked)]
    (into (vec top) (filter #(= user-id (:user_id %)) others))))

(defn company
  "Who was drawn to the team of the player the most and the least often, as
   peladas `together` out of the `peladas` both went to. Only counts people who
   came to a third of the peladas of the player: a guest of one night would
   have shared the team always or never. Goalkeepers stay out, they switch
   sides all night."
  [user-id attended-ids goalkeepers roster]
  (let [attended (set attended-ids)
        rows (filter (comp attended :pelada_id) roster)
        own-teams (into #{} (comp (filter #(= user-id (:user_id %))) (map :team_id)) rows)
        often (max 3 (quot (count attended) 3))
        share #(/ (:together %) (:peladas %))
        ranked (->> rows
                    (remove (comp (conj (set goalkeepers) user-id) :user_id))
                    (group-by :user_id)
                    (map (fn [[person lines]]
                           {:user_id person
                            :peladas (count (distinct (map :pelada_id lines)))
                            :together (count (distinct (map :pelada_id (filter (comp own-teams :team_id) lines))))}))
                    (filter #(<= often (:peladas %)))
                    (sort-by (juxt (comp - share) (comp - :peladas) (comp str :user_id))))
        [most others] (split-at list-size ranked)]
    {:most (vec most)
     :least (->> others
                 (sort-by (juxt share (comp - :peladas) (comp str :user_id)))
                 (take list-size)
                 vec)}))

(defn- best-companion
  "The person of `side` with the best rate of `result`. Ties go to whoever
   shared more matches."
  [played side result]
  (let [tally (reduce (fn [acc match]
                        (reduce (fn [a person]
                                  (-> a
                                      (update-in [person :matches] (fnil inc 0))
                                      (update-in [person :count] (fnil + 0)
                                                 (if (= result (:result match)) 1 0))))
                                acc
                                (get match side)))
                      {}
                      played)]
    (->> tally
         (map (fn [[person counts]] (assoc counts :user_id person)))
         (filter #(and (<= (min-shared-matches played) (:matches %)) (pos? (:count %))))
         (sort-by (juxt #(- (/ (:count %) (:matches %))) #(- (:matches %)) (comp str :user_id)))
         first)))

(defn- best-partner
  "Who the player built the most goals with, whichever of the two scored."
  [user-id goals]
  (->> goals
       (keep (fn [{:keys [scorer_id assister_id]}]
               (cond
                 (or (nil? assister_id) (= scorer_id assister_id)) nil
                 (= scorer_id user-id) [assister_id :received]
                 (= assister_id user-id) [scorer_id :given])))
       (reduce (fn [acc [person direction]] (update-in acc [person direction] (fnil inc 0))) {})
       (map (fn [[person {:keys [given received]}]]
              {:user_id person
               :given (or given 0)
               :received (or received 0)
               :goals (+ (or given 0) (or received 0))}))
       (sort-by (juxt (comp - :goals) (comp str :user_id)))
       first))

(defn decisive-wins
  "Wins that would not have been wins without the goals of the player."
  [user-id played goals]
  (let [own-by-match (frequencies (map :match_id (filter #(= user-id (:scorer_id %)) goals)))]
    (count (filter (fn [{:keys [id result goals_for goals_against]}]
                     (let [own (get own-by-match id 0)]
                       (and (= :win result)
                            (pos? own)
                            (<= (- goals_for own) goals_against))))
                   played))))

(defn rank-of
  "Position of `user-id` by `k`, with ties sharing a place, nil without a
   positive value."
  [user-id totals k]
  (let [own (get-in totals [user-id k] 0)]
    (when (pos? own)
      (inc (count (filter #(> (get % k 0) own) (vals totals)))))))

(defn- season-totals
  "Peladas, goals and assists of everyone in the group, counting the numbers
   registered by hand like the rankings of the group do."
  [participants manual]
  (->> (concat participants manual)
       (group-by :user_id)
       (into {} (map (fn [[user-id rows]]
                       [user-id {:peladas (count (distinct (keep :pelada_id rows)))
                                 :goals (reduce + 0 (map (comp score :goals) rows))
                                 :assists (reduce + 0 (map (comp score :assists) rows))}])))))

(defn- in-top-tenth? [rank total]
  (boolean (and rank (<= rank (max 1 (Math/ceil (/ total 10.0)))))))

(defn play-style
  "The one word for the season. Ordered from the rarest feat to the most common,
   so the first rule that fits is the most flattering true one."
  [{:keys [position peladas total-peladas titles goals-rank assists-rank players
           decisive goals assists]}]
  (cond
    (= "Goalkeeper" position) "wall"
    (in-top-tenth? goals-rank players) "scorer"
    (in-top-tenth? assists-rank players) "playmaker"
    (and (<= 3 titles) (<= 1/3 (/ titles (max 1 peladas)))) "lucky_charm"
    (<= 5 decisive) "decisive"
    (and (<= 8 peladas) (<= 9/10 (/ peladas (max 1 total-peladas)))) "ever_present"
    (and (<= 5 goals) (<= 5 assists)) "all_rounder"
    (= "Defender" position) "sheriff"
    :else "engine"))

(defn- best-night [entries]
  (let [involvement #(+ (get-in % [:user :goals] 0) (get-in % [:user :assists] 0))]
    (when-let [night (->> entries
                          (filter (comp pos? involvement))
                          (sort-by (juxt (comp - involvement)
                                         #(- (get-in % [:user :goals] 0))
                                         :scheduled_at))
                          first)]
      {:pelada_id (:id night)
       :scheduled_at (:scheduled_at night)
       :goals (get-in night [:user :goals] 0)
       :assists (get-in night [:user :assists] 0)})))

(defn- month-of [entry]
  (some-> (:scheduled_at entry) (subs 5 7) parse-long))

(defn- rating-summary [entries]
  (let [rated (filter #(get-in % [:user :score]) entries)
        mean #(/ (reduce + %) (double (count %)))
        rating #(get-in % [:user :score])]
    (when (seq rated)
      (let [best (apply max-key rating rated)]
        {:average (mean (map rating rated))
         :best {:pelada_id (:id best) :scheduled_at (:scheduled_at best) :score (rating best)}
         :by_month (->> rated
                        (group-by month-of)
                        (sort-by key)
                        (mapv (fn [[month rows]] {:month month :score (mean (map rating rows))})))
         :mvp_count (count (filter #(get-in % [:user :is_mvp]) entries))
         :garcom_count (count (filter #(get-in % [:user :is_garcom]) entries))}))))

(defn build
  "The whole review.
   - `entries`: closed peladas of every group of the player, as returned by the
     group history, each with its `:organization_id` and `:organization_name`;
   - `participants`: one row per player and pelada of the main group;
   - `positions`: final place of each team of the main group;
   - `manual`: goals and assists registered by hand, by user and group;
   - `matches`, `lineups`, `roster` and `goals`: the peladas the player was in;
   - `people`: `{user-id {:user_id :name :avatar_filename}}`."
  [{:keys [year user entries main-organization-id participants positions manual matches lineups roster goals people]}]
  (let [user-id (:id user)
        attended (vec (sort-by :scheduled_at (filter :user entries)))]
    (if (empty? attended)
      {:year year :has_data false}
      (let [own (fn [k] (reduce + 0 (concat (map #(get-in % [:user k] 0) attended)
                                            (map k (filter #(= user-id (:user_id %)) manual)))))
            played (player-matches user-id matches (match-squads matches lineups roster))
            results (frequencies (map :result played))
            in-main (->> entries
                         (filter #(= main-organization-id (:organization_id %)))
                         (sort-by :scheduled_at)
                         (drop-while (complement :user)))
            totals (season-totals participants (filter #(= main-organization-id (:organization_id %)) manual))
            main-totals (get totals user-id)
            players (count totals)
            goals-rank (rank-of user-id totals :goals)
            assists-rank (rank-of user-id totals :assists)
            group-goals (reduce + 0 (map :goals (vals totals)))
            decisive (decisive-wins user-id played goals)
            titles (count (filter #(= 1 (get-in % [:user :team_position])) attended))
            group-droughts (droughts participants positions
                                     (into {} (map (juxt :id :scheduled_at)) entries))
            goalkeepers (into #{}
                              (comp (filter #(= "Goalkeeper" (:player_position %))) (map :user_id))
                              (concat roster lineups))
            person (fn [found] (when found (merge found (get people (:user_id found)))))]
        {:year year
         :has_data true
         :group {:id main-organization-id
                 :name (:organization_name (first in-main))
                 :players players}
         :games {:peladas (count attended)
                 :matches (count played)
                 :minutes (quot (reduce + 0 (map :timer_accumulated_ms played)) 60000)
                 :teammates (count (into #{} (mapcat :teammates) played))}
         :scoring {:goals (own :goals)
                   :assists (own :assists)
                   :goals_rank goals-rank
                   :assists_rank assists-rank
                   :group_goals group-goals
                   :goals_share (when (pos? group-goals)
                                  (/ (* 100.0 (get main-totals :goals 0)) group-goals))
                   :decisive_wins decisive
                   :best_night (best-night attended)}
         :results {:wins (get results :win 0)
                   :draws (get results :draw 0)
                   :losses (get results :loss 0)
                   :titles titles
                   :longest_unbeaten (longest-run #(not= :loss (:result %)) played)
                   :longest_drought (get group-droughts user-id)
                   :drought_ranking (mapv person (drought-ranking user-id group-droughts))
                   :nights (mapv (fn [entry]
                                   {:pelada_id (:id entry)
                                    :scheduled_at (:scheduled_at entry)
                                    :position (get-in entry [:user :team_position])})
                                 attended)}
         :partner (person (best-partner user-id goals))
         :company (update-vals (company user-id (map :id attended) goalkeepers roster) (partial mapv person))
         :lucky_teammate (person (best-companion played :teammates :win))
         :nemesis (person (best-companion played :opponents :loss))
         :attendance {:present (count (filter :user in-main))
                      :total (count in-main)
                      :longest_streak (longest-run :user in-main)
                      :months (let [by-month (frequencies (map month-of attended))]
                                (mapv #(get by-month % 0) (range 1 13)))}
         :rating (rating-summary attended)
         :style (play-style {:position (:position user)
                             :peladas (count (filter :user in-main))
                             :total-peladas (count in-main)
                             :titles titles
                             :goals-rank goals-rank
                             :assists-rank assists-rank
                             :players players
                             :decisive decisive
                             :goals (own :goals)
                             :assists (own :assists)})}))))

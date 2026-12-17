(ns api-peladaapp.logic.vote
  (:require
   [api-peladaapp.helpers.time :as time])
  (:import
   [java.time Duration Instant]))

(defn ensure-not-self-vote
  [voter-id target-id]
  (when (= voter-id target-id)
    (throw (ex-info "Self vote not allowed"
                    {:type :bad-request
                     :message "Voter cannot vote for himself"}))))

(defn ensure-same-team
  "Ensure target player belongs to the same team as voter."
  [voter-team-id target-team-id]
  (when (and voter-team-id (not= voter-team-id target-team-id))
    (throw (ex-info "Target player is not in voter's team"
                    {:type :bad-request
                     :message "You can only vote for players from your team"}))))

(defn ensure-valid-stars
  [stars]
  (when-not (and (number? stars) (<= 1 stars 5))
    (throw (ex-info "Invalid vote stars"
                    {:type :bad-request
                     :message "Stars must be 1..5"}))))

(defn ensure-pelada-closed
  "Ensure pelada is closed before voting."
  [pelada]
  (when-not (= "closed" (:status pelada))
    (throw (ex-info "Pelada must be closed to vote"
                    {:type :bad-request
                     :message "Voting is only allowed after pelada is closed"}))))

(defn ensure-voting-window-open
  "Ensure voting is within 24 hours after pelada closed."
  [pelada]
  (let [closed-at (:closed-at pelada)]
    (when-not closed-at
      (throw (ex-info "Pelada has no closed_at timestamp"
                      {:type :bad-request
                       :message "Cannot determine voting window"})))
    (let [closed-instant (time/->instant closed-at)
          now (Instant/now)
          duration (Duration/between closed-instant now)
          limit (Duration/ofHours 24)]
      (when (pos? (.compareTo duration limit))
        (throw (ex-info "Voting window closed"
                        {:type :bad-request
                         :message "Voting is only allowed within 24 hours after pelada closes"}))))))

(defn validate-vote
  "Ensure vote payload conforms to rules. Returns original vote map."
  [{:keys [voter-id target-id stars] :as vote}]
  (ensure-not-self-vote voter-id target-id)
  (ensure-valid-stars stars)
  vote)

(defn validate-voting-eligibility
  "Validate that voting is allowed for this pelada."
  [pelada]
  (ensure-pelada-closed pelada)
  (ensure-voting-window-open pelada)
  pelada)

(def ^:private voting-window-hours 24)

(defn voting-open?
  "Check if voting is currently open for this pelada without throwing exceptions."
  [pelada]
  (boolean
   (when (and (= "closed" (:status pelada))
              (:closed-at pelada))
     (let [closed-instant (time/->instant (:closed-at pelada))
           duration (Duration/between closed-instant (Instant/now))]
       (not (pos? (.compareTo duration (Duration/ofHours voting-window-hours))))))))

(defn voting-ended?
  "Check if the pelada is closed and its voting window has ended."
  [pelada]
  (boolean (and (= "closed" (:status pelada))
                (not (voting-open? pelada)))))

(defn player-voting-enabled?
  "Determine if a player is enabled to vote in a pelada.
   If player has an explicit status in attendance, respects their voting_enabled flag.
   Otherwise, if they are a fixed goalkeeper, defaults to false, else defaults to true."
  [player-id attendance-voting-enabled gk-ids]
  (if (nil? attendance-voting-enabled)
    (not (contains? gk-ids player-id))
    (boolean attendance-voting-enabled)))

(def min-votes-for-score 3)

(defn calculate-player-average-stars
  "Calculate average stars for a player if at least `min-votes-for-score` distinct
   voters evaluated them; otherwise returns nil to preserve voter anonymity."
  [player-votes]
  (when (>= (count player-votes) min-votes-for-score)
    (let [distinct-voters (into #{} (map :voter-id) player-votes)]
      (when (>= (count distinct-voters) min-votes-for-score)
        (double (/ (transduce (map :stars) + 0 player-votes)
                   (count player-votes)))))))

(defn rank-players-by-average-stars
  "Sort players with a visible average-stars descending (ties broken by name),
   followed by players whose average-stars is nil."
  [player-scores]
  (sort-by (fn [p]
             [(if (some? (:average-stars p)) 0 1)
              (- (double (or (:average-stars p) 0.0)))
              (:name p)])
           player-scores))

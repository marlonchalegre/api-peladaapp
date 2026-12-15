(ns api-peladaapp.logic.grade)

(defn performance-from-stars
  "Maps average stars (1-5) to a performance score (1-10) using a curved mapping:
   1.0 -> 1.0
   2.0 -> 4.0
   3.0 -> 7.0
   4.0 -> 9.0
   5.0 -> 10.0
   Linear interpolation is used between points."
  [stars]
  (let [x (double (or stars 3.0))]
    (cond
      (<= x 1.0) 1.0
      (<= x 2.0) (+ 1.0 (* 3.0 (- x 1.0)))
      (<= x 3.0) (+ 4.0 (* 3.0 (- x 2.0)))
      (<= x 4.0) (+ 7.0 (* 2.0 (- x 3.0)))
      (<= x 5.0) (+ 9.0 (* 1.0 (- x 4.0)))
      :else 10.0)))

(def ^:const default-k 0.1)
(def ^:const default-max-delta 0.35)
(def ^:const min-votes-for-grade-update 2)

(defn calculate-new-grade
  "Calculates the new grade based on the current grade and the performance in a pelada.
   Uses an Exponential Moving Average approach with dampening factor K (default 0.1)
   and clamps the per-pelada change to +/- max-delta (default 0.35) so a single outlier
   day cannot aggressively swing a player's grade."
  ([old-grade performance]
   (calculate-new-grade old-grade performance default-k default-max-delta))
  ([old-grade performance k]
   (calculate-new-grade old-grade performance k default-max-delta))
  ([old-grade performance k max-delta]
   (let [current (double (or old-grade 5.0))
         perf (double performance)
         raw (+ (* current (- 1.0 k))
                (* perf k))
         delta (- raw current)
         clamped-delta (max (- (double max-delta))
                            (min (double max-delta) delta))]
     (-> (+ current clamped-delta)
         (max 1.0)
         (min 10.0)))))

(defn sufficient-votes-for-grade-update?
  "Returns true when a player received enough votes in a pelada to update their grade."
  [vote-count]
  (>= (int (or vote-count 0)) min-votes-for-grade-update))

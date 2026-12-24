(ns api-peladaapp.db.year-review
  "Rows a player's year in review is derived from."
  (:require
   [api-peladaapp.helpers.sql :as hsql]
   [honey.sql.helpers :as h]
   [next.jdbc :as jdbc]
   [schema.core :as s]))

(s/defn list-finished-matches :- [s/Any]
  [pelada-ids :- [s/Uuid] db]
  (when (seq pelada-ids)
    (let [query (-> (h/select :m.id :m.pelada_id :m.sequence :p.scheduled_at
                              :m.home_team_id :m.away_team_id :m.home_score :m.away_score
                              :m.winner_team_id :m.timer_accumulated_ms)
                    (h/from [:Matches :m])
                    (h/join [:Peladas :p] [:= :p.id :m.pelada_id])
                    (h/where [:= :m.status [:cast "finished" :match_status]]
                             [:in :m.pelada_id pelada-ids]))]
      (jdbc/execute! db (hsql/format query) hsql/opts))))

(s/defn list-lineups :- [s/Any]
  [pelada-ids :- [s/Uuid] db]
  (when (seq pelada-ids)
    (let [query (-> (h/select :ml.match_id :ml.team_id :op.user_id :u.name :u.avatar_filename
                              [:u.position :player_position])
                    (h/from [:MatchLineups :ml])
                    (h/join [:Matches :m] [:= :m.id :ml.match_id])
                    (h/join [:OrganizationPlayers :op] [:= :op.id :ml.player_id])
                    (h/join [:Users :u] [:= :u.id :op.user_id])
                    (h/where [:in :m.pelada_id pelada-ids]))]
      (jdbc/execute! db (hsql/format query) hsql/opts))))

(s/defn list-goals :- [s/Any]
  "Goals of the peladas with who scored and, when it was linked, who assisted."
  [pelada-ids :- [s/Uuid] db]
  (when (seq pelada-ids)
    (let [query (-> (h/select :goal.id :goal.match_id
                              [:scorer.user_id :scorer_id]
                              [[:max [:cast :assister.user_id :text]] :assister_id])
                    (h/from [:MatchEvents :goal])
                    (h/join [:Matches :m] [:= :m.id :goal.match_id])
                    (h/join [:OrganizationPlayers :scorer] [:= :scorer.id :goal.player_id])
                    (h/left-join [:MatchEvents :assist] [:and [:= :assist.parent_event_id :goal.id]
                                                         [:= :assist.event_type [:cast "assist" :match_event_type]]]
                                 [:OrganizationPlayers :assister] [:= :assister.id :assist.player_id])
                    (h/where [:= :goal.event_type [:cast "goal" :match_event_type]]
                             [:= :m.status [:cast "finished" :match_status]]
                             [:in :m.pelada_id pelada-ids])
                    (h/group-by :goal.id :goal.match_id :scorer.user_id))]
      (->> (jdbc/execute! db (hsql/format query) hsql/opts)
           (map #(update % :assister_id (fn [id] (some-> id parse-uuid))))))))

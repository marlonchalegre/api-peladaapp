(ns api-peladaapp.db.manual-stats
  (:require
   [api-peladaapp.adapters.manual-stats :as adapter.manual-stats]
   [api-peladaapp.helpers.sql :as hsql]
   [honey.sql.helpers :as h]
   [next.jdbc :as jdbc]
   [schema.core :as s]))

(s/defn upsert-manual-stats :- s/Int
  [{:keys [organization-id player-id year goals assists own-goals]} :- {:organization-id s/Uuid
                                                                        :player-id s/Uuid
                                                                        :year s/Int
                                                                        (s/optional-key :goals) (s/maybe s/Int)
                                                                        (s/optional-key :assists) (s/maybe s/Int)
                                                                        (s/optional-key :own-goals) (s/maybe s/Int)}
   db]
  (let [query (-> (h/insert-into :ManualStats)
                  (h/values [{:organization_id organization-id
                              :player_id player-id
                              :year year
                              :goals (or goals 0)
                              :assists (or assists 0)
                              :own_goals (or own-goals 0)}])
                  (h/on-conflict :organization_id :player_id :year)
                  (h/do-update-set
                   {:goals [:+ [[:coalesce :ManualStats.goals 0]] :excluded.goals]
                    :assists [:+ [[:coalesce :ManualStats.assists 0]] :excluded.assists]
                    :own_goals [:+ [[:coalesce :ManualStats.own_goals 0]] :excluded.own_goals]}))]
    (-> (jdbc/execute-one! db (hsql/format query) hsql/opts)
        hsql/affected-rows-count)))

(s/defn delete-manual-stats :- s/Int
  [organization-id :- s/Uuid player-id :- s/Uuid year :- s/Int db]
  (let [query (-> (h/delete-from :ManualStats)
                  (h/where [:= :organization_id organization-id]
                           [:= :player_id player-id]
                           [:= :year year]))]
    (-> (jdbc/execute-one! db (hsql/format query) hsql/opts)
        hsql/affected-rows-count)))

(s/defn list-manual-stats-by-org-and-year
  [organization-id :- s/Uuid year :- s/Int db]
  (let [query (-> (h/select :*)
                  (h/from :ManualStats)
                  (h/where [:= :organization_id organization-id]
                           [:= :year year]))]
    (->> (jdbc/execute! db (hsql/format query) hsql/opts)
         (map adapter.manual-stats/db->model))))

(s/defn list-manual-totals :- [s/Any]
  "Goals and assists registered by hand in the groups, by user. Year 0 means
   every year."
  [organization-ids :- [s/Uuid] year :- s/Int db]
  (when (seq organization-ids)
    (let [query (-> (h/select :ms.organization_id :op.user_id
                              [[:coalesce [:sum :ms.goals] 0] :goals]
                              [[:coalesce [:sum :ms.assists] 0] :assists])
                    (h/from [:ManualStats :ms])
                    (h/join [:OrganizationPlayers :op] [:= :op.id :ms.player_id])
                    (h/where (cond-> [:and [:in :ms.organization_id organization-ids]]
                               (pos? year) (conj [:= :ms.year year])))
                    (h/group-by :ms.organization_id :op.user_id))]
      (->> (jdbc/execute! db (hsql/format query) hsql/opts)
           (map #(-> % (update :goals int) (update :assists int)))))))

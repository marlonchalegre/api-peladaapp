(ns api-peladaapp.handlers.randomize
  (:require
   [api-peladaapp.controllers.pelada :as controller.pelada]
   [api-peladaapp.helpers.exception :as exception]
   [api-peladaapp.helpers.misc :as misc]
   [api-peladaapp.helpers.responses :as helper.response]
   [api-peladaapp.logic.authorization :as auth]
   [api-peladaapp.logic.draw :as logic.draw]
   [ring.util.response :as response]
   [schema.core :as s]))

(s/defschema RandomizeTeamsBody
  {:player_ids [s/Uuid]
   :players_per_team s/Int
   (s/optional-key :num_teams) s/Int
   (s/optional-key :algorithm) (apply s/enum logic.draw/algorithms)
   (s/optional-key :favor_drought) s/Bool
   (s/optional-key :use_history) s/Bool})

(defn randomize-teams
  [request]
  (try
    (if-let [pelada-id-str (-> request :params :id)]
      (let [pelada-id (misc/as-uuid pelada-id-str)
            {:keys [player_ids players_per_team num_teams algorithm use_history favor_drought]} (:body request)
            player-ids (map misc/as-uuid player_ids)
            user-id (auth/get-user-id-from-request request)
            db (:database request)
            pelada (controller.pelada/get-pelada pelada-id db)
            org-id (:organization-id pelada)]
        (auth/require-organization-admin! user-id org-id db)
        (let [result (logic.draw/draw-teams! pelada-id
                                             {:algorithm algorithm
                                              :use-history (true? use_history)
                                              :favor-drought (true? favor_drought)
                                              :player-ids player-ids
                                              :players-per-team players_per_team
                                              :num-teams num_teams}
                                             db)]
          (response/response (merge {:success true} result))))
      (helper.response/bad-request {:error "Missing pelada id"}))
    (catch Exception e (exception/api-exception-handler e))))

(defn swap-preview [request]
  (try
    (let [db (:database request)
          pelada-id (misc/as-uuid (get-in request [:params :id]))
          pelada (controller.pelada/get-pelada pelada-id db)
          {:keys [incoming_id outgoing_id target_id source_id]} (:body request)]
      (auth/require-organization-admin! (auth/get-user-id-from-request request) (:organization-id pelada) db)
      (response/response
       (logic.draw/swap-preview (assoc pelada :id pelada-id)
                                {:incoming (misc/as-uuid incoming_id) :outgoing (misc/as-uuid outgoing_id)
                                 :target (misc/as-uuid target_id) :source (misc/as-uuid source_id)} db)))
    (catch Exception e (exception/api-exception-handler e))))

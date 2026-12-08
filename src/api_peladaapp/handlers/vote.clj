(ns api-peladaapp.handlers.vote
  (:require
   [api-peladaapp.adapters.vote :as adapter.vote]
   [api-peladaapp.controllers.vote :as controller.vote]
   [api-peladaapp.db.pelada :as db.pelada]
   [api-peladaapp.helpers.exception :as exception]
   [api-peladaapp.helpers.misc :as misc]
   [api-peladaapp.helpers.responses :as responses :refer [ok]]
   [api-peladaapp.logic.authorization :as auth]))

(defn- authorize-pelada-voting! [pelada-id user-id db]
  (let [pelada (db.pelada/get-pelada pelada-id db)]
    (when-not pelada
      (throw (ex-info "Pelada not found" {:type :not-found :message "Pelada not found"})))
    (let [org-id (:organization-id pelada)]
      (auth/require-organization-member! user-id org-id db)
      (auth/require-feature-flag! org-id :peer_voting db))
    pelada))

(defn batch-cast [request]
  (try (let [db (:database request)
             pelada-id (misc/as-uuid (get-in request [:params :id]))
             user-id (auth/get-user-id-from-request request)
             body (:body request)
             votes (map (fn [v] {:target-id (misc/as-uuid (:target_id v)) :stars (:stars v)}) (:votes body))]
         (authorize-pelada-voting! pelada-id user-id db)
         (let [voting-info (controller.vote/get-voting-info pelada-id user-id db)
               voter-player-id (:voter-player-id voting-info)]
           (if-not voter-player-id
             (responses/forbidden {:message (or (:message voting-info) "User cannot vote in this pelada")})
             (ok (adapter.vote/batch-vote-model->response
                  (controller.vote/batch-cast-votes pelada-id voter-player-id votes db))))))
       (catch Exception e (exception/api-exception-handler e))))

(defn voting-info [request]
  (try (let [db (:database request)
             pelada-id (misc/as-uuid (get-in request [:params :id]))
             user-id (auth/get-user-id-from-request request)]
         (authorize-pelada-voting! pelada-id user-id db)
         ;; Use adapter to convert kebab-case internal model to snake_case response
         (ok (adapter.vote/voting-info-model->response
              (controller.vote/get-voting-info pelada-id user-id db))))
       (catch Exception e (exception/api-exception-handler e))))

(defn voting-results [request]
  (try (let [db (:database request)
             pelada-id (misc/as-uuid (get-in request [:params :id]))
             user-id (auth/get-user-id-from-request request)]
         (authorize-pelada-voting! pelada-id user-id db)
         (ok (adapter.vote/voting-results-model->response
              (controller.vote/get-voting-results pelada-id user-id db))))
       (catch Exception e (exception/api-exception-handler e))))

(defn voting-status [request]
  (try (let [db (:database request)
             pelada-id (misc/as-uuid (get-in request [:params :id]))
             user-id (auth/get-user-id-from-request request)]
         (authorize-pelada-voting! pelada-id user-id db)
         (ok (adapter.vote/voting-status-model->response
              (controller.vote/get-voting-status pelada-id user-id db))))
       (catch Exception e (exception/api-exception-handler e))))

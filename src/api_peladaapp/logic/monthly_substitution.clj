(ns api-peladaapp.logic.monthly-substitution
  (:require
   [api-peladaapp.db.monthly-substitution :as db.monthly-sub]
   [api-peladaapp.db.player :as db.player]
   [next.jdbc :as jdbc]
   [schema.core :as s]))

(defn- assert-org-player! [player org-id label]
  (when-not (and player (= (:organization-id player) org-id))
    (throw (ex-info (str label " does not belong to this organization")
                    {:type :not-found :message (str label " not found in this organization")}))))

(s/defn substitute-player!
  [org-id permanent-player-id temporary-player-id start-date db]
  (jdbc/with-transaction [tx db]
    ;; Lock the permanent player record to prevent concurrent substitutions for the same player
    (let [permanent-player (db.player/get-player permanent-player-id tx true)
          temporary-player (db.player/get-player temporary-player-id tx true)]

      (assert-org-player! permanent-player org-id "Permanent player")
      (assert-org-player! temporary-player org-id "Temporary player")

      (when-not (= (:member-type permanent-player) "mensalista")
        (throw (ex-info "Permanent player must be a mensalista"
                        {:type :bad-request :message "Permanent player must be a mensalista"})))

      (when (db.monthly-sub/get-active-substitution-by-permanent-player permanent-player-id tx)
        (throw (ex-info "Permanent player already has an active substitute"
                        {:type :bad-request :message "Permanent player already has an active substitute"})))

      (when (db.monthly-sub/get-active-substitution-by-temporary-player temporary-player-id tx)
        (throw (ex-info "Temporary player is already substituting someone else"
                        {:type :bad-request :message "Temporary player is already substituting someone else"})))

      ;; Create substitution record
      (db.monthly-sub/create-substitution!
       {:organization_id org-id
        :permanent_player_id permanent-player-id
        :temporary_player_id temporary-player-id
        :start_date start-date
        :active true}
       tx)

      ;; Update statuses
      (db.player/update-player permanent-player-id {:member-type "diarista_temporario"} tx)
      (db.player/update-player temporary-player-id {:member-type "mensalista_temporario"} tx)

      {:status :success})))

(s/defn end-substitution!
  [org-id sub-id end-date db]
  (jdbc/with-transaction [tx db]
    (let [sub (db.monthly-sub/get-substitution-by-id sub-id tx)]
      (when-not (and sub (= (:organization_id sub) org-id))
        (throw (ex-info "Substitution not found" {:type :not-found :message "Substitution not found"})))

      (when-not (and (:active sub)
                     (db.monthly-sub/end-substitution! org-id sub-id end-date tx))
        (throw (ex-info "Substitution already ended" {:type :bad-request})))

      ;; Revert statuses
      ;; Permanent goes back to mensalista
      (db.player/update-player (:permanent_player_id sub) {:member-type "mensalista"} tx)
      ;; Temporary goes back to diarista (assuming default)
      (db.player/update-player (:temporary_player_id sub) {:member-type "diarista"} tx)

      {:status :success})))

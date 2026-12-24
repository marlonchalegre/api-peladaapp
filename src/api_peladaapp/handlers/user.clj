(ns api-peladaapp.handlers.user
  (:require
   [api-peladaapp.adapters.user :as adapter.user]
   [api-peladaapp.controllers.user :as controller.user]
   [api-peladaapp.db.user :as db.user]
   [api-peladaapp.helpers.exception :as exception]
   [api-peladaapp.helpers.pagination :as pagination]
   [api-peladaapp.helpers.responses :as responses]
   [api-peladaapp.logic.authorization :as auth]
   [buddy.hashers :as hashers]))

(defn- create-action [request]
  (let [body (-> request :body)
        db (-> request :database)]
    (-> body
        adapter.user/create-request->model
        (controller.user/create-user db)
        adapter.user/model->response)))

(defn create [request]
  (try (-> request
           create-action
           responses/created)
       (catch Exception e
         (exception/api-exception-handler e))))

(defn list-all [request]
  (try
    (let [db (-> request :database)
          identity (:identity request)
          _ (when-not (:is-global-admin? identity)
              (throw (ex-info "Forbidden: Global admin access required"
                              {:type :forbidden :message "You don't have permission to list all users."})))
          query-params (:query-params request)
          pagination (pagination/parse-pagination-params query-params)
          users-data (controller.user/list-users db pagination)
          users-models (:data users-data)
          users-responses (map #(adapter.user/model->response % false) users-models)]
      (responses/ok users-responses (:headers users-data)))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn search [request]
  (try
    (let [db (-> request :database)
          identity (:identity request)
          current-user-id (:id identity)
          is-global-admin? (:is-global-admin? identity)
          admin-orgs (:admin_orgs identity)
          _ (when-not (or is-global-admin? (seq admin-orgs))
              (throw (ex-info "Forbidden: Search users access required"
                              {:type :forbidden :message "You don't have permission to search users."})))
          query-params (:query-params request)
          query (get query-params "q" "")
          pagination (pagination/parse-pagination-params query-params)
          ;; If not global admin, only search users within shared organizations
          users-data (if is-global-admin?
                       (controller.user/search-users db query pagination)
                       (controller.user/search-users-in-shared-orgs db current-user-id query pagination))
          users-models (:data users-data)
          users-responses (map #(adapter.user/model->response % (not is-global-admin?)) users-models)]
      (responses/ok users-responses (:headers users-data)))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn get-by-id [request]
  (try
    (let [id (-> request :params :id parse-uuid)
          db (-> request :database)]
      (auth/require-self-or-admin! request id)
      (-> (controller.user/get-user id db)
          (adapter.user/model->response false)
          responses/ok))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn profile-dashboard [request]
  (try
    (let [id (-> request :params :id parse-uuid)
          year (or (some-> (get-in request [:query-params "year"]) str Integer/parseInt) 0)
          db (-> request :database)]
      (auth/require-self-or-admin! request id)
      (responses/ok (controller.user/get-profile-dashboard id year db)))
    (catch NumberFormatException _
      (responses/bad-request "Invalid ID or Year format"))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn year-review [request]
  (try
    (let [id (-> request :params :id parse-uuid)
          year (-> request :params :year Integer/parseInt)
          db (-> request :database)]
      (if (or (nil? id) (not (pos? year)))
        (responses/bad-request "Invalid ID or Year format")
        (do
          (auth/require-self-or-admin! request id)
          (responses/ok (controller.user/get-year-review id year db)))))
    (catch NumberFormatException _
      (responses/bad-request "Invalid ID or Year format"))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn update-profile [request]  (try
                                  (let [id (-> request :params :id parse-uuid)
                                        body (-> request :body)
                                        db (-> request :database)]
                                    (auth/require-self-or-admin! request id)
                                    (-> (adapter.user/update-profile-request->model body)
                                        (controller.user/update-user-profile id db)
                                        (adapter.user/model->response false)
                                        responses/ok))
                                  (catch Exception e
                                    (exception/api-exception-handler e))))

(defn delete [request]
  (try
    (let [id (-> request :params :id parse-uuid)
          db (-> request :database)]
      (auth/require-self-or-admin! request id)
      (controller.user/delete-user id db)
      (responses/no-content))
    (catch Exception e
      (exception/api-exception-handler e))))

(defn reset-password [request]
  (try
    (let [id (-> request :params :id parse-uuid)
          db (-> request :database)
          body (-> request :body)
          new-password (or (get body :password) (get body "password"))]
      (auth/require-self-or-admin! request id)
      (if (and new-password (>= (count new-password) 4))
        (let [hashed-password (hashers/encrypt new-password)]
          (db.user/update-password id hashed-password db)
          (responses/ok {:id id :message "Password updated successfully"}))
        (responses/bad-request {:error "Invalid password. Password must be at least 4 characters long."})))
    (catch Exception e
      (exception/api-exception-handler e))))

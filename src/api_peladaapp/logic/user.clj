(ns api-peladaapp.logic.user
  (:require
   [api-peladaapp.models.user :as models.user]
   [buddy.hashers :as hashers]
   [buddy.sign.jwt :as jwt]
   [schema.core :as s])
  (:import
   (java.time Instant)))

(def token-ttl-seconds (* 30 24 60 60))

(s/defn encrypt-password :- models.user/User
  [user :- models.user/User]
  (if (contains? user :password)
    (update user :password hashers/encrypt)
    user))

(s/defn refresh-token :- s/Str
  "Signs a fresh JWT from existing claims with a renewed :iat and :exp."
  [claims :- {s/Keyword s/Any}
   secret :- s/Str]
  (let [now (.getEpochSecond (Instant/now))]
    (-> (dissoc claims :iat :exp)
        (assoc :iat now :exp (+ now token-ttl-seconds))
        (jwt/sign secret {:alg :hs512}))))

(s/defn build-token :- s/Str
  [{:keys [id email phone admin-orgs avatar-filename is-global-admin]} :- (assoc models.user/User :admin-orgs [s/Uuid])
   secret :- s/Str]
  (refresh-token {:id id
                  :email email
                  :phone phone
                  :avatar_filename avatar-filename
                  :admin? (true? is-global-admin)
                  :is-global-admin? (true? is-global-admin)
                  :admin_orgs (or admin-orgs [])}
                 secret))



(ns api-peladaapp.voting-results-restriction-test
  (:require
   [api-peladaapp.helpers.misc :as misc]
   [api-peladaapp.helpers.sql :as hsql]
   [api-peladaapp.test-helpers :as th]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [honey.sql.helpers :as h]
   [next.jdbc :as jdbc]
   [next.jdbc.result-set :as rs]
   [ring.mock.request :as mock]))

(use-fixtures :each th/test-system-fixture)

(defn- exec! [ds query]
  (jdbc/execute! ds (hsql/format query) {:builder-fn rs/as-unqualified-lower-maps}))

(defn- expire-voting-window! [ds pelada-id]
  (let [old-date (.minus (java.time.OffsetDateTime/now) (java.time.Duration/ofHours 26))]
    (exec! ds (-> (h/update :Peladas)
                  (h/set {:closed_at [[:cast old-date :timestamp]]})
                  (h/where [:= :id (misc/as-uuid pelada-id)])))))

(defn- setup-closed-pelada!
  [app ds {:keys [org-name admin-email participant-emails non-participant-emails peer-voting?]}]
  (let [token-admin (th/register-and-login! app {:name "Admin" :email admin-email :password "pass"})
        auth-admin (th/auth-cookie token-admin)
        auth-by-email (into {admin-email auth-admin}
                            (for [email (concat participant-emails non-participant-emails)]
                              [email (th/auth-cookie (th/register-and-login! app {:name email :email email :password "pass"}))]))
        org-id (:id (th/decode-body (app (-> (mock/request :post "/api/organizations")
                                             (mock/json-body {:name org-name})
                                             auth-admin))))]
    (when (some? peer-voting?)
      (exec! ds (-> (h/update :OrganizationFeatureFlags)
                    (h/set {:peer_voting peer-voting?})
                    (h/where [:= :organization_id (misc/as-uuid org-id)]))))
    (doseq [email (concat participant-emails non-participant-emails)]
      (let [uid (th/user-id-by-email ds email)]
        (exec! ds (-> (h/insert-into :OrganizationPlayers)
                      (h/values [{:organization_id (misc/as-uuid org-id) :user_id (misc/as-uuid uid)}])))))
    (let [pelada-id (:id (th/decode-body (app (-> (mock/request :post "/api/peladas")
                                                  (mock/json-body {:organization_id org-id :num_teams 2})
                                                  auth-admin))))
          t1-id (:id (th/decode-body (app (-> (mock/request :post "/api/teams")
                                              (mock/json-body {:pelada_id pelada-id :name "Team A"})
                                              auth-admin))))
          player-id-by-email (into {admin-email (th/player-id-by-user-id ds (th/user-id-by-email ds admin-email) org-id)}
                                   (for [email (concat participant-emails non-participant-emails)]
                                     [email (th/player-id-by-user-id ds (th/user-id-by-email ds email) org-id)]))]
      (doseq [email (cons admin-email participant-emails)]
        (exec! ds (-> (h/insert-into :TeamPlayers)
                      (h/values [{:team_id (misc/as-uuid t1-id)
                                  :player_id (misc/as-uuid (get player-id-by-email email))}]))))
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close-attendance")) auth-admin))
      (th/save-preview-schedule! app auth-admin pelada-id)
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/begin")) auth-admin))
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close")) auth-admin))
      {:org-id org-id
       :pelada-id pelada-id
       :auth-by-email auth-by-email
       :player-id-by-email player-id-by-email})))

(deftest voting-results-restriction-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        {:keys [pelada-id auth-by-email player-id-by-email]}
        (setup-closed-pelada! app ds {:org-name "Restriction Org"
                                      :admin-email "admin@test.com"
                                      :participant-emails ["p1@test.com" "p2@test.com"]
                                      :non-participant-emails ["p3@test.com"]})
        auth-admin (get auth-by-email "admin@test.com")
        auth-p1 (get auth-by-email "p1@test.com")
        auth-p2 (get auth-by-email "p2@test.com")
        auth-p3 (get auth-by-email "p3@test.com")
        p-admin-id (get player-id-by-email "admin@test.com")
        p1-id (get player-id-by-email "p1@test.com")]

    ;; Player 1 votes
    (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
             (mock/json-body {:voter_id p1-id
                              :votes [{:target_id p-admin-id :stars 5}]})
             auth-p1))

    (expire-voting-window! ds pelada-id)

    (testing "Admin can access results even if didn't vote"
      (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-admin))]
        (is (= 200 (:status resp)))))

    (testing "Player 1 (participated and voted) can access results"
      (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-p1))]
        (is (= 200 (:status resp)))))

    (testing "Player 2 (participated and DID NOT vote) CANNOT access results"
      (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-p2))
            body (th/decode-body resp)]
        (is (= 403 (:status resp)))
        (is (= "Você precisa votar para ter acesso aos resultados da pelada." (:message body)))))

    (testing "Player 3 (did NOT participate) can access results"
      (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-p3))]
        (is (= 200 (:status resp)))))

    (testing "Outsider (not in organization) CANNOT access voting status or results"
      (let [outsider-token (th/register-and-login! app {:name "Outsider" :email "outsider-vote@test.com" :password "pass"})
            auth-outsider (th/auth-cookie outsider-token)
            status-resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-status")) auth-outsider))
            results-resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-outsider))]
        (is (= 403 (:status status-resp)))
        (is (= 403 (:status results-resp)))))))

(deftest voting-and-results-work-without-peer-voting-flag-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        {:keys [pelada-id auth-by-email player-id-by-email]}
        (setup-closed-pelada! app ds {:org-name "Free Voting Org"
                                      :admin-email "admin-free@test.com"
                                      :participant-emails ["p1-free@test.com"]
                                      :peer-voting? false})
        auth-p1 (get auth-by-email "p1-free@test.com")
        p-admin-id (get player-id-by-email "admin-free@test.com")
        p1-id (get player-id-by-email "p1-free@test.com")]

    (testing "Voting info, status, and batch vote work even when peer_voting flag is false"
      (let [info-resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-info")) auth-p1))
            status-resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-status")) auth-p1))
            cast-resp (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
                               (mock/json-body {:voter_id p1-id
                                                :votes [{:target_id p-admin-id :stars 5}]})
                               auth-p1))]
        (is (= 200 (:status info-resp)))
        (is (= 200 (:status status-resp)))
        (is (= 200 (:status cast-resp)))))

    (expire-voting-window! ds pelada-id)

    (testing "Voting results are accessible when peer_voting flag is false"
      (let [results-resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-p1))]
        (is (= 200 (:status results-resp)))))))

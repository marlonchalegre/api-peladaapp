(ns api-peladaapp.voting-results-test
  (:require
   [api-peladaapp.db.player :as db.player]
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

(defn- set-closed-at-hours-ago! [ds pelada-id hours]
  (let [ts (.minus (java.time.OffsetDateTime/now) (java.time.Duration/ofHours hours))]
    (exec! ds (-> (h/update :Peladas) (h/set {:closed_at ts}) (h/where [:= :id (misc/as-uuid pelada-id)])))))

(defn- get-mvp-player [app auth-cookie pelada-id player-id]
  (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-cookie))
        body (th/decode-body resp)]
    {:status (:status resp)
     :body body
     :player (first (filter #(= player-id (misc/as-uuid (:player_id %))) (:mvp body)))}))

(deftest voting-results-and-status-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)

        ;; Setup: Admin, Player 1, Player 2
        token-admin (th/register-and-login! app {:name "Admin" :email "admin@test.com" :password "pass"})
        auth-admin (th/auth-cookie token-admin)
        token-p1 (th/register-and-login! app {:name "Player 1" :email "p1@test.com" :password "pass"})
        auth-p1 (th/auth-cookie token-p1)
        _ (th/register-and-login! app {:name "Player 2" :email "p2@test.com" :password "pass"})

        org-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/organizations")
                                                           (mock/json-body {:name "Voting Results Org"})
                                                           auth-admin)))))]

    ;; Add players to org
    (doseq [email ["p1@test.com" "p2@test.com"]]
      (let [uid (th/user-id-by-email ds email)]
        (db.player/insert-player {:organization-id org-id :user-id uid} ds)))

    (let [pelada-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/peladas")
                                                                (mock/json-body {:organization_id org-id :num_teams 2})
                                                                auth-admin)))))
          t1-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/teams")
                                                            (mock/json-body {:pelada_id pelada-id :name "Team A"})
                                                            auth-admin)))))
          p-admin-id (th/player-id-by-user-id ds (th/user-id-by-email ds "admin@test.com") org-id)
          p1-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p1@test.com") org-id)
          p2-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p2@test.com") org-id)]
      (doseq [pid [p-admin-id p1-id p2-id]]
        (exec! ds (-> (h/insert-into :TeamPlayers) (h/values [{:team_id (misc/as-uuid t1-id) :player_id (misc/as-uuid pid)}]))))

      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close-attendance")) auth-admin))
      (th/save-preview-schedule! app auth-admin pelada-id)
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/begin")) auth-admin))
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close")) auth-admin))

      (testing "Accessing results while voting is open should fail"
        (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-admin))
              body (th/decode-body resp)]
          (is (= 400 (:status resp)))
          (is (= "Results are only available after the voting period ends (24h after close)." (:message body)))))

      (testing "Accessing status while voting is open should succeed"
        (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-status")) auth-admin))
              body (th/decode-body resp)]
          (is (= 200 (:status resp)))
          (is (contains? body :voters))
          (is (= 3 (:total_eligible body)))
          (is (= 0 (:total_voted body)))))

      (testing "Voting updates status"
        ;; Player 1 votes for Admin and Player 2
        (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
                 (mock/json-body {:voter_id p1-id
                                  :votes [{:target_id p-admin-id :stars 5}
                                          {:target_id p2-id :stars 4}]})
                 auth-p1))

        (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-status")) auth-admin))
              body (th/decode-body resp)]
          (is (= 1 (:total_voted body)))
          (let [p1-status (first (filter #(= p1-id (misc/as-uuid (:player_id %))) (:voters body)))]
            (is (true? (:has_voted p1-status))))))

      (testing "Accessing results after voting window closes should succeed"
        ;; Force close-at to be more than 24h ago
        (let [old-date (.minus (java.time.OffsetDateTime/now) (java.time.Duration/ofHours 26))]
          (exec! ds (-> (h/update :Peladas) (h/set {:closed_at old-date}) (h/where [:= :id (misc/as-uuid pelada-id)]))))

        (let [resp (app (-> (mock/request :get (str "/api/peladas/" pelada-id "/voting-results")) auth-admin))
              body (th/decode-body resp)]
          (is (= 200 (:status resp)))
          (is (contains? body :mvp))
          (is (contains? body :voters))
          (is (= 1 (:total_voted body)))

          ;; Check MVP results: with only 1 vote, average_stars must be hidden (nil)
          (let [mvp-admin (first (filter #(= p-admin-id (misc/as-uuid (:player_id %))) (:mvp body)))
                mvp-p2 (first (filter #(= p2-id (misc/as-uuid (:player_id %))) (:mvp body)))]
            (is (nil? (:average_stars mvp-admin)))
            (is (nil? (:average_stars mvp-p2)))))))))

(deftest voting-results-minimum-evaluations-threshold-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)

        token-admin (th/register-and-login! app {:name "Admin" :email "admin-min@test.com" :password "pass"})
        auth-admin (th/auth-cookie token-admin)
        token-p1 (th/register-and-login! app {:name "Player 1" :email "p1-min@test.com" :password "pass"})
        auth-p1 (th/auth-cookie token-p1)
        token-p2 (th/register-and-login! app {:name "Player 2" :email "p2-min@test.com" :password "pass"})
        auth-p2 (th/auth-cookie token-p2)
        token-p3 (th/register-and-login! app {:name "Player 3" :email "p3-min@test.com" :password "pass"})
        auth-p3 (th/auth-cookie token-p3)
        _ (th/register-and-login! app {:name "Player 4" :email "p4-min@test.com" :password "pass"})

        org-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/organizations")
                                                           (mock/json-body {:name "Min Votes Org"})
                                                           auth-admin)))))]

    (doseq [email ["p1-min@test.com" "p2-min@test.com" "p3-min@test.com" "p4-min@test.com"]]
      (let [uid (th/user-id-by-email ds email)]
        (db.player/insert-player {:organization-id org-id :user-id uid} ds)))

    (let [pelada-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/peladas")
                                                                (mock/json-body {:organization_id org-id :num_teams 2})
                                                                auth-admin)))))
          t1-id (misc/as-uuid (:id (th/decode-body (app (-> (mock/request :post "/api/teams")
                                                            (mock/json-body {:pelada_id pelada-id :name "Team A"})
                                                            auth-admin)))))
          p-admin-id (th/player-id-by-user-id ds (th/user-id-by-email ds "admin-min@test.com") org-id)
          p1-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p1-min@test.com") org-id)
          p2-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p2-min@test.com") org-id)
          p3-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p3-min@test.com") org-id)
          p4-id (th/player-id-by-user-id ds (th/user-id-by-email ds "p4-min@test.com") org-id)]
      (doseq [pid [p-admin-id p1-id p2-id p3-id p4-id]]
        (exec! ds (-> (h/insert-into :TeamPlayers) (h/values [{:team_id (misc/as-uuid t1-id) :player_id (misc/as-uuid pid)}]))))

      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close-attendance")) auth-admin))
      (th/save-preview-schedule! app auth-admin pelada-id)
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/begin")) auth-admin))
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/close")) auth-admin))

      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
               (mock/json-body {:voter_id p1-id :votes [{:target_id p4-id :stars 5}]})
               auth-p1))
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
               (mock/json-body {:voter_id p2-id :votes [{:target_id p4-id :stars 3}]})
               auth-p2))

      (set-closed-at-hours-ago! ds pelada-id 26)
      (testing "With 2 evaluations, average_stars is nil"
        (let [{:keys [status player]} (get-mvp-player app auth-admin pelada-id p4-id)]
          (is (= 200 status))
          (is (nil? (:average_stars player)))))

      (set-closed-at-hours-ago! ds pelada-id 1)
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
               (mock/json-body {:voter_id p3-id :votes [{:target_id p4-id :stars 4}
                                                        {:target_id p1-id :stars 5}]})
               auth-p3))

      (set-closed-at-hours-ago! ds pelada-id 26)
      (testing "With 3 distinct evaluations, average_stars is revealed while <3 remains nil"
        (let [{:keys [status body player]} (get-mvp-player app auth-admin pelada-id p4-id)
              p1-res (first (filter #(= p1-id (misc/as-uuid (:player_id %))) (:mvp body)))]
          (is (= 200 status))
          (is (= 4.0 (:average_stars player)))
          (is (nil? (:average_stars p1-res)))))

      (set-closed-at-hours-ago! ds pelada-id 1)
      (app (-> (mock/request :post (str "/api/peladas/" pelada-id "/votes/batch"))
               (mock/json-body {:voter_id p-admin-id :votes [{:target_id p4-id :stars 2}]})
               auth-admin))

      (set-closed-at-hours-ago! ds pelada-id 26)
      (testing "Average updates when a 4th distinct evaluation is received"
        (let [{:keys [status player]} (get-mvp-player app auth-admin pelada-id p4-id)]
          (is (= 200 status))
          (is (= 3.5 (:average_stars player))))))))

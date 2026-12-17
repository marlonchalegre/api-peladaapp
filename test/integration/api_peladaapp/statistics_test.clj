(ns integration.api-peladaapp.statistics-test
  (:require
   [api-peladaapp.helpers.sql :as hsql]
   [api-peladaapp.test-helpers :as th]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [honey.sql.helpers :as h]
   [medley.core :as medley.core]
   [next.jdbc :as jdbc]
   [next.jdbc.result-set :as rs]
   [ring.mock.request :as mock]))

(use-fixtures :each th/test-system-fixture)

(defn- exec-one! [ds query]
  (let [result (jdbc/execute-one! ds (hsql/format query) {:builder-fn rs/as-unqualified-lower-maps})]
    (medley.core/assoc-some result :id (or (:id result) (get result "id") (first (vals result))))))

(defn- exec! [ds query]
  (jdbc/execute! ds (hsql/format query) {:builder-fn rs/as-unqualified-lower-maps}))

(deftest organization-statistics-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        _ (th/register-and-login! app {:name "User 1" :email "user_1_3882@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "user_1_3882@test.com")

        org-resp (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org Test 9337 8072 5211 2091 9111 9041 7462 5454 3094"}]) (h/returning :id)))
        org-id (:id org-resp)
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user-id] [:= :organization_id org-id]))))

        pelada-resp (exec-one! ds (-> (h/insert-into :Peladas) (h/values [{:organization_id org-id :scheduled_at [[:cast "2026-01-10 10:00:00" :timestamp]] :status [:cast "closed" :pelada_status]}]) (h/returning :id)))
        pelada-id (:id pelada-resp)
        team-a-resp (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team A"}]) (h/returning :id)))
        team-a-id (:id team-a-resp)
        team-b-resp (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team B"}]) (h/returning :id)))
        team-b-id (:id team-b-resp)
        match-resp (exec-one! ds (-> (h/insert-into :Matches) (h/values [{:pelada_id pelada-id :home_team_id team-a-id :away_team_id team-b-id :sequence 1 :status [:cast "finished" :match_status]}]) (h/returning :id)))
        match-id (:id match-resp)]

    (exec! ds (-> (h/insert-into :MatchLineups) (h/values [{:match_id match-id :team_id team-a-id :player_id player-id}])))
    (exec! ds (-> (h/insert-into :MatchEvents) (h/values [{:match_id match-id :player_id player-id :event_type [:cast "goal" :match_event_type]}
                                                          {:match_id match-id :player_id player-id :event_type [:cast "goal" :match_event_type]}
                                                          {:match_id match-id :player_id player-id :event_type [:cast "assist" :match_event_type]}]))))

  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        org-id (:id (exec-one! ds (-> (h/select :id) (h/from :Organizations) (h/where [:= :name "Org Test 9337 8072 5211 2091 9111 9041 7462 5454 3094"]))))
        token (th/register-and-login! app {:name "User 1" :email "user_1_3882@test.com" :password "pass123"})
        response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                          (mock/query-string {:year 2026})
                          ((th/auth-cookie token))))
        body (th/decode-body response)
        stat (first body)]
    (is (= 200 (:status response)))
    (is (= 1 (:peladas_played stat)))
    (is (= 2 (:goal stat)))
    (is (= 1 (:assist stat)))
    (is (= 0 (:own_goal stat)))
    (is (= 0.0 (:avg_rating stat)))))

(deftest organization-statistics-with-rating-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "User Rating" :email "rating_7781@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "rating_7781@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user-id] [:= :organization_id org-id]))))

        pelada-id (:id (exec-one! ds (-> (h/insert-into :Peladas) (h/values [{:organization_id org-id :scheduled_at [[:cast "2026-03-13 10:00:00" :timestamp]] :status [:cast "closed" :pelada_status]}]) (h/returning :id))))
        team-id (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team Rating"}]) (h/returning :id))))
        opp-id (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Opponent"}]) (h/returning :id))))
        match-id (:id (exec-one! ds (-> (h/insert-into :Matches) (h/values [{:pelada_id pelada-id :home_team_id team-id :away_team_id opp-id :sequence 1 :status [:cast "finished" :match_status]}]) (h/returning :id))))]

    (exec! ds (-> (h/insert-into :MatchLineups) (h/values [{:match_id match-id :team_id team-id :player_id player-id}])))

    ;; Add Votes
    (exec! ds (-> (h/insert-into :Votes) (h/values [{:pelada_id pelada-id :voter_id player-id :target_id player-id :stars 5}])))

    (let [_ (th/register-and-login! app {:name "User 2" :email "user_2_4420@test.com" :password "pass123"})
          user2-id (th/user-id-by-email ds "user_2_4420@test.com")
          _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user2-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
          player2-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user2-id] [:= :organization_id org-id]))))]
      (exec! ds (-> (h/insert-into :Votes) (h/values [{:pelada_id pelada-id :voter_id player2-id :target_id player-id :stars 4}]))))

    (let [response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                            (mock/query-string {:year 2026})
                            ((th/auth-cookie token))))
          body (th/decode-body response)
          stat (first (filter #(= "User Rating" (:player_name %)) body))]
      (is (= 200 (:status response)))
      (is (= 9.5 (:avg_rating stat))))))

(deftest zero-stats-player-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "Zero Stats User" :email "zero_3591@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "zero_3591@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                          (mock/query-string {:year 2026})
                          ((th/auth-cookie token))))
        body (th/decode-body response)]
    (is (= 200 (:status response)))
    (is (empty? body) "Players with no participation should not be in statistics")))

(deftest empty-year-statistics-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "User" :email "user_7036@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "user_7036@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                          (mock/query-string {:year 2026})
                          ((th/auth-cookie token))))
        body (th/decode-body response)]
    (is (= 200 (:status response)))
    (is (empty? body))))

(deftest statistics-all-years-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "Legacy User" :email "legacy_5722@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "legacy_5722@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user-id] [:= :organization_id org-id]))))

        ;; Old pelada from 2025
        pelada-id (:id (exec-one! ds (-> (h/insert-into :Peladas) (h/values [{:organization_id org-id :scheduled_at [[:cast "2025-05-15 10:00:00" :timestamp]] :status [:cast "closed" :pelada_status]}]) (h/returning :id))))
        team-a-id (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Legacy Team A"}]) (h/returning :id))))
        _ (exec-one! ds (-> (h/insert-into :Matches) (h/values [{:pelada_id pelada-id :home_team_id team-a-id :away_team_id team-a-id :sequence 1 :status [:cast "finished" :match_status]}]) (h/returning :id)))]

    ;; Add Player to TeamPlayers (Simulating legacy data structure)
    (exec! ds (-> (h/insert-into :TeamPlayers) (h/values [{:team_id team-a-id :player_id player-id}])))

    (testing "Query without year should return data from all years"
      (let [response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                              ((th/auth-cookie token))))
            body (th/decode-body response)
            stat (first body)]
        (is (= 200 (:status response)))
        (is (= 1 (:peladas_played stat)))))))

(deftest statistics-participation-logic-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "User" :email "user_6337@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "user_6337@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers) (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user-id] [:= :organization_id org-id]))))

        pelada-id (:id (exec-one! ds (-> (h/insert-into :Peladas) (h/values [{:organization_id org-id :scheduled_at [[:cast "2026-06-01 10:00:00" :timestamp]] :status [:cast "closed" :pelada_status]}]) (h/returning :id))))
        team-id (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team A"}]) (h/returning :id))))
        opponent-id (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team B"}]) (h/returning :id))))
        match-id (:id (exec-one! ds (-> (h/insert-into :Matches) (h/values [{:pelada_id pelada-id :home_team_id team-id :away_team_id opponent-id :sequence 1 :status [:cast "finished" :match_status]}]) (h/returning :id))))]

    ;; Player participated but NO events
    (exec! ds (-> (h/insert-into :MatchLineups) (h/values [{:match_id match-id :team_id team-id :player_id player-id}])))

    (let [response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                            (mock/query-string {:year 2026})
                            ((th/auth-cookie token))))
          body (th/decode-body response)
          stat (first (filter #(= (str player-id) (str (:player_id %))) body))]
      (is (= 200 (:status response)))
      (is (= 1 (:peladas_played stat)) "Should count peladas via participation even without events"))))

(deftest statistics-unauthorized-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org"}]) (h/returning :id))))

        response (app (mock/request :get (str "/api/organizations/" org-id "/statistics")))]
      ;; Should return 401 Unauthorized because no token is provided
    (is (= 401 (:status response)))))

(deftest statistics-titles-and-total-peladas-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "Title Chaser" :email "title_chaser@test.com" :password "pass123"})
        user-id (th/user-id-by-email ds "title_chaser@test.com")
        _ (th/register-and-login! app {:name "Title Rival" :email "title_rival@test.com" :password "pass123"})
        rival-user-id (th/user-id-by-email ds "title_rival@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org Titles"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers)
                        (h/values [{:organization_id org-id :user_id user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}
                                   {:organization_id org-id :user_id rival-user-id :grade 5.0 :member_type [:cast "diarista" :member_type]}])))
        player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id user-id] [:= :organization_id org-id]))))
        rival-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id rival-user-id] [:= :organization_id org-id]))))

        pelada-id (:id (exec-one! ds (-> (h/insert-into :Peladas)
                                         (h/values [{:organization_id org-id
                                                     :scheduled_at [[:cast "2026-07-20 10:00:00" :timestamp]]
                                                     :status [:cast "closed" :pelada_status]}])
                                         (h/returning :id))))
        champ-team (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Champions"}]) (h/returning :id))))
        other-team (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Runners-up"}]) (h/returning :id))))
        match-id (:id (exec-one! ds (-> (h/insert-into :Matches)
                                        (h/values [{:pelada_id pelada-id :home_team_id champ-team :away_team_id other-team
                                                    :sequence 1 :home_score 3 :away_score 1
                                                    :status [:cast "finished" :match_status]}])
                                        (h/returning :id))))]
    (exec! ds (-> (h/insert-into :TeamPlayers)
                  (h/values [{:team_id champ-team :player_id player-id}
                             {:team_id other-team :player_id rival-id}])))
    (exec! ds (-> (h/insert-into :MatchLineups)
                  (h/values [{:match_id match-id :team_id champ-team :player_id player-id}
                             {:match_id match-id :team_id other-team :player_id rival-id}])))

    (let [response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                            (mock/query-string {:year 2026})
                            ((th/auth-cookie token))))
          body (th/decode-body response)
          winner (first (filter #(= "Title Chaser" (:player_name %)) body))
          loser (first (filter #(= "Title Rival" (:player_name %)) body))]
      (testing "champion-team players earn a title; runners-up do not"
        (is (= 200 (:status response)))
        (is (= 1 (:titles winner)))
        (is (= 0 (:titles loser))))
      (testing "total_peladas counts the organization's closed peladas for the year"
        (is (= 1 (:total_peladas winner)))
        (is (= 1 (:total_peladas loser)))))))

(deftest goalkeeper-statistics-test
  (let [app (-> th/*test-system* :app :app-handler)
        db-val (-> th/*test-system* :database :database)
        ds (if (fn? db-val) (db-val) db-val)
        token (th/register-and-login! app {:name "Goleiro Azul" :email "gk_azul@test.com" :password "pass123"})
        gk-user-id (th/user-id-by-email ds "gk_azul@test.com")
        _ (th/register-and-login! app {:name "Outfield Player" :email "outfield_gk@test.com" :password "pass123"})
        out-user-id (th/user-id-by-email ds "outfield_gk@test.com")

        org-id (:id (exec-one! ds (-> (h/insert-into :Organizations) (h/values [{:name "Org GK Stats"}]) (h/returning :id))))
        _ (exec! ds (-> (h/insert-into :OrganizationPlayers)
                        (h/values [{:organization_id org-id :user_id gk-user-id :grade 5.0 :member_type [:cast "mensalista" :member_type]}
                                   {:organization_id org-id :user_id out-user-id :grade 5.0 :member_type [:cast "mensalista" :member_type]}])))
        gk-player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id gk-user-id] [:= :organization_id org-id]))))
        out-player-id (:id (exec-one! ds (-> (h/select :id) (h/from :OrganizationPlayers) (h/where [:= :user_id out-user-id] [:= :organization_id org-id]))))

        pelada-id (:id (exec-one! ds (-> (h/insert-into :Peladas)
                                         (h/values [{:organization_id org-id
                                                     :scheduled_at [[:cast "2026-08-10 10:00:00" :timestamp]]
                                                     :status [:cast "closed" :pelada_status]}])
                                         (h/returning :id))))
        team-a (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team A"}]) (h/returning :id))))
        team-b (:id (exec-one! ds (-> (h/insert-into :Teams) (h/values [{:pelada_id pelada-id :name "Team B"}]) (h/returning :id))))
        ;; Match 1: Team A (home) wins 3-1 -> GK concedes 1, wins 1
        match-1 (:id (exec-one! ds (-> (h/insert-into :Matches)
                                       (h/values [{:pelada_id pelada-id :home_team_id team-a :away_team_id team-b
                                                   :sequence 1 :home_score 3 :away_score 1
                                                   :status [:cast "finished" :match_status]}])
                                       (h/returning :id))))
        ;; Match 2: Team B (away) draws 2-2 -> GK on Team B concedes 2, wins 0
        match-2 (:id (exec-one! ds (-> (h/insert-into :Matches)
                                       (h/values [{:pelada_id pelada-id :home_team_id team-a :away_team_id team-b
                                                   :sequence 2 :home_score 2 :away_score 2
                                                   :status [:cast "finished" :match_status]}])
                                       (h/returning :id))))
        ;; Match 3: scheduled (should be ignored for GK stats)
        match-3 (:id (exec-one! ds (-> (h/insert-into :Matches)
                                       (h/values [{:pelada_id pelada-id :home_team_id team-a :away_team_id team-b
                                                   :sequence 3 :home_score 0 :away_score 5
                                                   :status [:cast "scheduled" :match_status]}])
                                       (h/returning :id))))]
    (exec! ds (-> (h/insert-into :MatchLineups)
                  (h/values [{:match_id match-1 :team_id team-a :player_id gk-player-id :is_goalkeeper true}
                             {:match_id match-1 :team_id team-b :player_id out-player-id :is_goalkeeper false}
                             {:match_id match-2 :team_id team-b :player_id gk-player-id :is_goalkeeper true}
                             {:match_id match-3 :team_id team-a :player_id gk-player-id :is_goalkeeper true}])))

    (let [response (app (-> (mock/request :get (str "/api/organizations/" org-id "/statistics"))
                            (mock/query-string {:year 2026})
                            ((th/auth-cookie token))))
          body (th/decode-body response)
          gk-stat (first (filter #(= "Goleiro Azul" (:player_name %)) body))
          out-stat (first (filter #(= "Outfield Player" (:player_name %)) body))]
      (is (= 200 (:status response)))
      (is (= 2 (:gk_matches gk-stat)))
      (is (= 3 (:gk_goals_conceded gk-stat)))
      (is (= 1 (:gk_wins gk-stat)))
      (is (= 0 (:gk_matches out-stat)))
      (is (= 0 (:gk_goals_conceded out-stat)))
      (is (= 0 (:gk_wins out-stat))))))

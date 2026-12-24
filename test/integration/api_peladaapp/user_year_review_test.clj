(ns integration.api-peladaapp.user-year-review-test
  (:require
   [api-peladaapp.helpers.sql :as hsql]
   [api-peladaapp.test-helpers :as th]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [honey.sql.helpers :as h]
   [next.jdbc :as jdbc]
   [next.jdbc.result-set :as rs]
   [ring.mock.request :as mock]))

(use-fixtures :each th/test-system-fixture)

(defn- insert! [ds table row]
  (:id (jdbc/execute-one! ds
                          (hsql/format (-> (h/insert-into table) (h/values [row]) (h/returning :id)))
                          {:builder-fn rs/as-unqualified-lower-maps})))

(defn- request-review [app token user-id year]
  (app (-> (mock/request :get (str "/api/user/" user-id "/year-review/" year))
           ((th/auth-cookie token)))))

(defn- new-user! [app ds name email]
  (let [token (th/register-and-login! app {:name name :email email :password "pass123"})]
    {:token token :id (th/user-id-by-email ds email)}))

(deftest user-year-review-test
  (let [app (-> th/*test-system* :app :app-handler)
        ds (-> th/*test-system* :database :database)
        scorer (new-user! app ds "Review Scorer" "review_scorer@test.com")
        partner (new-user! app ds "Review Partner" "review_partner@test.com")
        rival (new-user! app ds "Review Rival" "review_rival@test.com")
        org-id (insert! ds :Organizations {:name "Org Review"})
        player (fn [user] (insert! ds :OrganizationPlayers
                                   {:organization_id org-id :user_id (:id user) :grade 5.0
                                    :member_type [:cast "mensalista" :member_type]}))
        [scorer-player partner-player rival-player] (mapv player [scorer partner rival])
        pelada-id (insert! ds :Peladas {:organization_id org-id
                                        :scheduled_at [[:cast "2026-09-10 19:00:00" :timestamp]]
                                        :closed_at [[:cast "2026-09-10 21:00:00" :timestamp]]
                                        :status [:cast "closed" :pelada_status]})
        home (insert! ds :Teams {:pelada_id pelada-id :name "Time A"})
        away (insert! ds :Teams {:pelada_id pelada-id :name "Time B"})
        _ (doseq [[team who] [[home scorer-player] [home partner-player] [away rival-player]]]
            (insert! ds :TeamPlayers {:team_id team :player_id who}))
        match-id (insert! ds :Matches {:pelada_id pelada-id :home_team_id home :away_team_id away :sequence 1
                                       :timer_accumulated_ms 720000 :status [:cast "finished" :match_status]})
        goal-id (insert! ds :MatchEvents {:match_id match-id :player_id scorer-player
                                          :event_type [:cast "goal" :match_event_type]})
        _ (insert! ds :MatchEvents {:match_id match-id :player_id partner-player :parent_event_id goal-id
                                    :event_type [:cast "assist" :match_event_type]})]
    (testing "tells the season of the player in one call"
      (let [response (request-review app (:token scorer) (:id scorer) 2026)
            body (th/decode-body response)]
        (is (= 200 (:status response)))
        (is (true? (:has_data body)))
        (is (= "Org Review" (get-in body [:group :name])))
        (is (= {:peladas 1 :matches 1 :minutes 12 :teammates 1} (:games body)))
        (is (= 1 (get-in body [:scoring :goals])))
        (is (= 1 (get-in body [:scoring :decisive_wins])))
        (is (= {:wins 1 :draws 0 :losses 0 :titles 1}
               (select-keys (:results body) [:wins :draws :losses :titles])))
        (is (= {:name "Review Partner" :goals 1 :received 1 :given 0}
               (select-keys (:partner body) [:name :goals :received :given])))
        (is (= {:most [] :least []} (:company body)) "One pelada is too little to compare")
        (is (nil? (get-in body [:results :longest_drought])) "Champion in the only pelada")
        (is (= [["Review Rival" 1 1]]
               (map (juxt :name :peladas :rank) (get-in body [:results :drought_ranking]))))
        (is (nil? (:rating body)) "Nobody voted")))
    (testing "counts what the group registered by hand, as the home and the profile do"
      (insert! ds :ManualStats {:organization_id org-id :player_id scorer-player :year 2026 :goals 5 :assists 2})
      (insert! ds :ManualStats {:organization_id org-id :player_id scorer-player :year 2025 :goals 50 :assists 9})
      (is (= {:goals 6 :assists 2}
             (select-keys (:scoring (th/decode-body (request-review app (:token scorer) (:id scorer) 2026)))
                          [:goals :assists])))
      (let [dashboard (th/decode-body
                       (app (-> (mock/request :get (str "/api/user/" (:id scorer) "/profile-dashboard?year=2026"))
                                ((th/auth-cookie (:token scorer))))))]
        (is (= {:goals 6 :assists 2} (select-keys (:summary dashboard) [:goals :assists])))
        (is (= [{:goals 6 :assists 2}] (map #(select-keys % [:goals :assists]) (:groups dashboard))))))
    (testing "a year without peladas says so"
      (is (= {:year 2025 :has_data false}
             (th/decode-body (request-review app (:token scorer) (:id scorer) 2025)))))
    (testing "only the player can open it"
      (is (= 403 (:status (request-review app (:token rival) (:id scorer) 2026)))))
    (testing "rejects a year that is not a positive number or an invalid user id"
      (is (= 400 (:status (request-review app (:token scorer) (:id scorer) "abc"))))
      (is (= 400 (:status (request-review app (:token scorer) (:id scorer) 0))))
      (is (= 400 (:status (request-review app (:token scorer) "not-a-uuid" 2026)))))))

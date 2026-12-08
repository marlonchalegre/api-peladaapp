(ns api-peladaapp.waha-test
  (:require
   [api-peladaapp.config :as config]
   [api-peladaapp.logic.waha :as waha]
   [clj-http.client :as http]
   [clojure.data.json :as json]
   [clojure.test :refer [deftest is testing]]))

(deftest healthcheck-test
  (testing "Returns UP when WAHA is running"
    (with-redefs [http/get (fn [_ _] {:status 200 :body "{\"version\": \"1.0.0\"}"})]
      (let [result (waha/healthcheck)]
        (is (= "UP" (:status result)))
        (is (= "1.0.0" (get-in result [:details "version"]))))))

  (testing "Returns DOWN when WAHA returns error status"
    (with-redefs [http/get (fn [_ _] {:status 500})]
      (let [result (waha/healthcheck)]
        (is (= "DOWN" (:status result)))
        (is (re-find #"Unexpected status" (:error result))))))

  (testing "Returns DOWN when request fails"
    (with-redefs [http/get (fn [_ _] (throw (Exception. "Connection refused")))]
      (let [result (waha/healthcheck)]
        (is (= "DOWN" (:status result)))
        (is (= "Connection refused" (:error result)))))))

(deftest resume-session-test
  (testing "Returns success when session starts"
    (with-redefs [http/post (fn [_ _] {:status 200})]
      (let [result (waha/resume-session "default")]
        (is (= "success" (:status result)))
        (is (re-find #"started/resumed" (:message result))))))

  (testing "Returns error when session start fails"
    (with-redefs [http/post (fn [_ _] {:status 404})]
      (let [result (waha/resume-session "default")]
        (is (= "error" (:status result)))
        (is (re-find #"Unexpected status: 404" (:error result)))))))

(deftest start-session-test
  (testing "Returns success when session created"
    (with-redefs [http/post (fn [_ _] {:status 201})]
      (let [result (waha/start-session "default")]
        (is (= "success" (:status result)))
        (is (re-find #"created and started" (:message result)))))))

(deftest stop-session-test
  (testing "Returns success when session deleted"
    (with-redefs [http/delete (fn [_ _] {:status 204})]
      (let [result (waha/stop-session "default")]
        (is (= "success" (:status result)))
        (is (re-find #"stopped/deleted" (:message result)))))))

(deftest restart-session-test
  (testing "Restarts session successfully"
    (with-redefs [waha/stop-session (fn [_] {:status "success"})
                  waha/start-session (fn [_] {:status "success"})
                  waha/sleep (fn [_] nil)]
      (let [result (waha/restart-session "default")]
        (is (= "success" (:status result)))))))

(deftest normalize-phone-test
  (testing "Brazilian numbers (DDD 11-28) - keep 9th digit"
    (is (= "5511999999999@c.us" (waha/normalize-phone "5511999999999")))
    (is (= "5521988887777@c.us" (waha/normalize-phone "+55 (21) 98888-7777"))))

  (testing "Brazilian numbers (DDD > 28) - remove 9th digit"
    (is (= "554188887777@c.us" (waha/normalize-phone "5541988887777")))
    (is (= "554188887777@c.us" (waha/normalize-phone "+55 (41) 98888-7777"))))

  (testing "Brazilian numbers (DDD > 28) - keep if 8 digits"
    (is (= "554188887777@c.us" (waha/normalize-phone "554188887777"))))

  (testing "Brazilian numbers (DDD > 28) - keep if 9 digits but not starting with 9"
    (is (= "5531888888888@c.us" (waha/normalize-phone "5531888888888"))))

  (testing "Non-Brazilian numbers"
    (is (= "12025550123@c.us" (waha/normalize-phone "+1 202-555-0123"))))

  (testing "Empty or nil phone"
    (is (nil? (waha/normalize-phone "")))
    (is (nil? (waha/normalize-phone nil)))))

(deftest send-message-test
  (let [config {:waha-api-url "http://waha:3000" :waha-instance "default" :waha-group-id "12345"}
        secret-key "waha-secret-123"]
    (testing "Sends message successfully with X-Api-Key when trusted"
      (with-redefs [config/get-key (fn [k] (if (= k :waha-api-key) secret-key nil))
                    http/post (fn [url opts]
                                (is (= "http://waha:3000/api/sendText" url))
                                (is (= secret-key (get-in opts [:headers "X-Api-Key"])))
                                (let [body (json/read-str (:body opts) :key-fn keyword)]
                                  (is (= "default" (:session body)))
                                  (is (= "12345" (:chatId body)))
                                  (is (= "hello" (:text body)))
                                  (is (nil? (:mentions body))))
                                {:status 200})]
        (is (= {:status 200} (waha/send-message config "hello")))))

    (testing "Sends message without X-Api-Key when untrusted"
      (with-redefs [config/get-key (fn [k] (if (= k :waha-api-key) secret-key nil))
                    waha/resolve-host-addresses (fn [_] [(java.net.InetAddress/getByAddress "untrusted-waha" (byte-array [93 184 216 34]))])
                    http/post (fn [_ opts]
                                (is (nil? (get-in opts [:headers "X-Api-Key"])))
                                {:status 200})]
        (waha/send-message {:waha-api-url "http://untrusted-waha:3000" :waha-instance "default" :waha-group-id "12345"} "hello")))

    (testing "Includes mentions when provided"
      (with-redefs [http/post (fn [_ opts]
                                (let [body (json/read-str (:body opts) :key-fn keyword)]
                                  (is (= ["all"] (:mentions body))))
                                {:status 200})]
        (waha/send-message config "hello" ["all"])))

    (testing "Handles exception when HTTP post throws"
      (with-redefs [http/post (fn [_ _] (throw (Exception. "Failed to connect")))]
        (let [result (waha/send-message config "hello")]
          (is (= "Failed to connect" (:error result))))))))

(deftest send-poll-test
  (let [config {:waha-api-url "http://waha:3000" :waha-instance "default" :waha-group-id "12345"}]
    (testing "Sends poll successfully"
      (with-redefs [http/post (fn [url opts]
                                (is (= "http://waha:3000/api/sendPoll" url))
                                (let [body (json/read-str (:body opts) :key-fn keyword)]
                                  (is (= "default" (:session body)))
                                  (is (= "12345" (:chatId body)))
                                  (is (= "Question?" (get-in body [:poll :name])))
                                  (is (= ["Opt1" "Opt2"] (get-in body [:poll :options])))
                                  (is (false? (get-in body [:poll :multipleAnswers]))))
                                {:status 200})]
        (is (= {:status 200} (waha/send-poll config "Question?" ["Opt1" "Opt2"])))))

    (testing "Sends poll with multipleAnswers true when option is set"
      (with-redefs [http/post (fn [_ opts]
                                (let [body (json/read-str (:body opts) :key-fn keyword)]
                                  (is (true? (get-in body [:poll :multipleAnswers]))))
                                {:status 200})]
        (waha/send-poll config "Question?" ["Opt1" "Opt2"] true)))

    (testing "Handles exception when HTTP post throws"
      (with-redefs [http/post (fn [_ _] (throw (Exception. "Failed to post poll")))]
        (let [result (waha/send-poll config "Question?" ["Opt1" "Opt2"])]
          (is (= "Failed to post poll" (:error result))))))))

(deftest waha-url-validation-security-test
  (let [secret-key "waha-secret-123"]
    (testing "trusted-waha-url? only matches exact parsed internal hosts and returns strict booleans"
      (is (true? (waha/trusted-waha-url? "http://waha:3000")))
      (is (true? (waha/trusted-waha-url? "http://backend:8000")))
      (is (false? (waha/trusted-waha-url? "")))
      (is (false? (waha/trusted-waha-url? nil)))
      (is (false? (waha/trusted-waha-url? "http://waha.example.com:3000")))
      (is (false? (waha/trusted-waha-url? "http://backend:8000/internal/waha/restart")))
      (is (false? (waha/trusted-waha-url? "http://waha:pass@example.com:3000")))
      (is (false? (waha/trusted-waha-url? "http://waha:@example.com:3000"))))

    (testing "URLs with userinfo, query, fragment, or internal path are rejected without calling http/post or leaking API key"
      (doseq [bad-url ["http://waha:pass@example.com:3000"
                       "http://waha:@example.com:3000"
                       "http://backend:8000/internal/waha/restart?"
                       "http://waha:3000/foo#bar"]]
        (with-redefs [config/get-key (fn [k] (if (= k :waha-api-key) secret-key nil))
                      http/post (fn [_ _] (throw (AssertionError. "http/post should not be called")))]
          (let [msg-res (waha/send-message {:waha-api-url bad-url :waha-instance "default" :waha-group-id "12345"} "hi")
                poll-res (waha/send-poll {:waha-api-url bad-url :waha-instance "default" :waha-group-id "12345"} "Q?" ["A" "B"])]
            (is (= "Invalid or disallowed WAHA API URL" (:error msg-res)) (str "Failed for URL: " bad-url))
            (is (= "Invalid or disallowed WAHA API URL" (:error poll-res)) (str "Failed for URL: " bad-url))))))

    (testing "Disallowed loopback, trailing-dot, CGNAT, IPv6 ULA, private, link-local, and non-HTTP URLs are rejected"
      (doseq [bad-url ["http://127.0.0.1:8000"
                       "http://localhost:8000"
                       "http://localhost.:8000"
                       "http://169.254.169.254"
                       "http://100.64.0.1"
                       "http://[fc00::1]"
                       "http://10.0.0.1"
                       "http://192.168.1.1"
                       "file:///etc/passwd"
                       ""]]
        (with-redefs [http/post (fn [_ _] (throw (AssertionError. "http/post should not be called")))]
          (let [msg-res (waha/send-message {:waha-api-url bad-url :waha-instance "default" :waha-group-id "12345"} "hi")
                poll-res (waha/send-poll {:waha-api-url bad-url :waha-instance "default" :waha-group-id "12345"} "Q?" ["A" "B"])]
            (is (= "Invalid or disallowed WAHA API URL" (:error msg-res)) (str "Failed for URL: " bad-url))
            (is (= "Invalid or disallowed WAHA API URL" (:error poll-res)) (str "Failed for URL: " bad-url))))))

    (testing "Unresolvable hostnames fail closed"
      (with-redefs [waha/resolve-host-addresses (fn [_] (throw (java.net.UnknownHostException. "nope")))
                    http/post (fn [_ _] (throw (AssertionError. "http/post should not be called")))]
        (let [res (waha/send-message {:waha-api-url "http://does-not-exist.example.com:3000" :waha-instance "default" :waha-group-id "12345"} "hi")]
          (is (= "Invalid or disallowed WAHA API URL" (:error res))))))))


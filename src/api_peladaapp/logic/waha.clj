(ns api-peladaapp.logic.waha
  (:require
   [api-peladaapp.config :as config]
   [clj-http.client :as http]
   [clojure.data.json :as json]
   [clojure.string :as str]
   [clojure.tools.logging :as log])
  (:import
   (java.net InetAddress URI UnknownHostException)))

(def ^:private invalid-waha-url-result
  {:valid? false :error "Invalid or disallowed WAHA API URL"})

(defn- parse-uri [url]
  (when-not (str/blank? url)
    (try
      (URI. (str/trim url))
      (catch Exception _ nil))))

(defn- normalize-host [host]
  (some-> host str/lower-case (str/replace #"\.+$" "")))

(defn- uri-port [^URI uri]
  (let [p (.getPort uri)]
    (if (neg? p)
      (case (some-> (.getScheme uri) str/lower-case)
        "http" 80
        "https" 443
        -1)
      p)))

(defn- clean-uri-parts? [^URI uri]
  (let [scheme (some-> (.getScheme uri) str/lower-case)
        host (normalize-host (.getHost uri))]
    (and (#{"http" "https"} scheme)
         (not (str/blank? host))
         (nil? (.getUserInfo uri))
         (nil? (.getRawQuery uri))
         (nil? (.getRawFragment uri)))))

(defn- trusted-waha-uri? [^URI uri scheme host]
  (let [raw-path (str/replace (or (.getRawPath uri) "") #"/+$" "")]
    (boolean
     (or (and (#{"waha" "backend"} host)
              (str/blank? raw-path))
         (when-let [default-uri (parse-uri (System/getenv "WAHA_API_URL"))]
           (and (clean-uri-parts? default-uri)
                (= scheme (some-> (.getScheme default-uri) str/lower-case))
                (= host (normalize-host (.getHost default-uri)))
                (= (uri-port uri) (uri-port default-uri))
                (= raw-path (str/replace (or (.getRawPath default-uri) "") #"/+$" ""))))))))

(defn trusted-waha-url?
  "Returns true only if waha-api-url matches the server-configured WAHA_API_URL
   (by parsed scheme, host, port, and base path) or targets the internal waha/backend
   Docker services, with no userinfo, query, fragment, or arbitrary path."
  [waha-api-url]
  (boolean
   (when-let [uri (parse-uri waha-api-url)]
     (when (clean-uri-parts? uri)
       (trusted-waha-uri? uri
                          (str/lower-case (.getScheme uri))
                          (normalize-host (.getHost uri)))))))

(defn resolve-host-addresses
  "Resolves DNS addresses for host. Extracted as a seam for deterministic testing."
  [host]
  (InetAddress/getAllByName host))

(defn- disallowed-address? [^InetAddress addr]
  (let [bytes (.getAddress addr)
        len (alength bytes)]
    (or (.isLoopbackAddress addr)
        (.isLinkLocalAddress addr)
        (.isAnyLocalAddress addr)
        (.isSiteLocalAddress addr)
        (.isMulticastAddress addr)
        ;; IPv4 CGNAT (100.64.0.0/10)
        (and (= 4 len)
             (= 100 (bit-and 0xff (aget bytes 0)))
             (= 64 (bit-and 0xc0 (bit-and 0xff (aget bytes 1)))))
        ;; IPv6 ULA (fc00::/7)
        (and (= 16 len)
             (= 0xfc (bit-and 0xfe (bit-and 0xff (aget bytes 0))))))))

(defn validate-waha-url
  "Validates a WAHA base URL against SSRF and credential-leakage vectors."
  [waha-api-url]
  (let [trimmed (some-> waha-api-url str/trim)
        uri (parse-uri trimmed)
        scheme (some-> uri .getScheme str/lower-case)
        host (some-> uri .getHost normalize-host)]
    (if-not (and uri (clean-uri-parts? uri))
      invalid-waha-url-result
      (let [normalized-url (str/replace trimmed #"/+$" "")]
        (cond
          (trusted-waha-uri? uri scheme host)
          {:valid? true :trusted? true :url normalized-url}

          (or (= host "localhost")
              (str/ends-with? host ".local")
              (str/ends-with? host ".internal"))
          invalid-waha-url-result

          :else
          (let [blocked? (try
                           (some disallowed-address? (resolve-host-addresses host))
                           (catch UnknownHostException _ true)
                           (catch Exception _ true))]
            (if blocked?
              invalid-waha-url-result
              {:valid? true :trusted? false :url normalized-url})))))))

(defn normalize-phone
  "Normalizes a phone number for WhatsApp JID.
   For Brazilian numbers (starting with 55):
   - If DDD is 11-28, keep the 9th digit.
   - If DDD is > 28, remove the 9th digit (if present).
   Always returns digits only + @c.us"
  [phone]
  (let [digits (str/replace (or phone "") #"\D" "")]
    (if (str/starts-with? digits "55")
      (let [ddd (subs digits 2 4)
            number (subs digits 4)
            ddd-int (try (Integer/parseInt ddd) (catch Exception _ 0))]
        (if (and (> ddd-int 28) (= (count number) 9) (str/starts-with? number "9"))
          (str "55" ddd (subs number 1) "@c.us")
          (str digits "@c.us")))
      (if (seq digits)
        (str digits "@c.us")
        nil))))

(defn- post-waha-json!
  [waha-api-url endpoint-path payload error-label]
  (let [validation (validate-waha-url waha-api-url)]
    (if-not (:valid? validation)
      (do
        (log/warn "Blocked invalid or disallowed WAHA URL:" waha-api-url)
        {:error (:error validation)})
      (let [url (str (:url validation) endpoint-path)
            api-key (when (:trusted? validation) (config/get-key :waha-api-key))
            body (json/write-str payload)]
        (try
          (http/post url
                     {:body body
                      :content-type :json
                      :accept :json
                      :headers (when api-key {"X-Api-Key" api-key})})
          (catch Exception e
            (log/error e error-label)
            {:error (.getMessage e)}))))))

(defn send-message
  "Sends a text message via WAHA API.
   config: {:waha-api-url ... :waha-instance ... :waha-group-id ...}
   text: the message content
   mentions: (optional) list of jids to mention, or [\"all\"]"
  ([config text] (send-message config text nil))
  ([{:keys [waha-api-url waha-instance waha-group-id]} text mentions]
   (log/info "Sending WAHA message to" waha-group-id "via" waha-instance (when (seq mentions) (str "mentions: " mentions)))
   (post-waha-json! waha-api-url
                    "/api/sendText"
                    (cond-> {:session waha-instance
                             :chatId waha-group-id
                             :text text}
                      (seq mentions) (assoc :mentions mentions))
                    "Failed to send WAHA message")))

(defn send-poll
  "Sends a poll via WAHA API.
   config: {:waha-api-url ... :waha-instance ... :waha-group-id ...}
   question: the poll question
   options: list of strings
   multiple-answers?: boolean (default false)"
  ([config question options] (send-poll config question options false))
  ([{:keys [waha-api-url waha-instance waha-group-id]} question options multiple-answers?]
   (log/info "Sending WAHA poll to" waha-group-id "via" waha-instance ":" question)
   (post-waha-json! waha-api-url
                    "/api/sendPoll"
                    {:session waha-instance
                     :chatId waha-group-id
                     :poll {:name question
                            :options options
                            :multipleAnswers (boolean multiple-answers?)}}
                    "Failed to send WAHA poll")))

(defn healthcheck
  "Checks if WAHA service is up by calling server version endpoint."
  []
  (let [base-url (or (System/getenv "WAHA_API_URL") "http://localhost:8080/waha")
        url (str base-url "/api/server/version")
        api-key (config/get-key :waha-api-key)]
    (try
      (let [response (http/get url
                               {:accept :json
                                :headers (when api-key {"X-Api-Key" api-key})})]
        (if (= 200 (:status response))
          {:status "UP" :details (json/read-str (:body response))}
          {:status "DOWN" :error (str "Unexpected status: " (:status response))}))
      (catch Exception e
        {:status "DOWN" :error (.getMessage e)}))))

(defn resume-session
  "Starts a WAHA session by name."
  [session-name]
  (let [base-url (or (System/getenv "WAHA_API_URL") "http://localhost:8080/waha")
        url (str base-url "/api/sessions/" session-name "/start")
        api-key (config/get-key :waha-api-key)]
    (try
      (let [response (http/post url
                                {:accept :json
                                 :headers (when api-key {"X-Api-Key" api-key})})]
        (if (or (= 200 (:status response)) (= 201 (:status response)))
          {:status "success" :message (str "Session " session-name " started/resumed")}
          {:status "error" :error (str "Unexpected status: " (:status response))}))
      (catch Exception e
        {:status "error" :error (.getMessage e)}))))

(defn start-session
  "Creates and starts a new WAHA session."
  [session-name]
  (let [base-url (or (System/getenv "WAHA_API_URL") "http://localhost:8080/waha")
        url (str base-url "/api/sessions")
        api-key (config/get-key :waha-api-key)
        payload {:name session-name
                 :engine "GOWS" ;; Using GOWS as per docker-compose.yml
                 :start true}
        body (json/write-str payload)]
    (try
      (let [response (http/post url
                                {:body body
                                 :content-type :json
                                 :accept :json
                                 :headers (when api-key {"X-Api-Key" api-key})})]
        (if (or (= 200 (:status response)) (= 201 (:status response)))
          {:status "success" :message (str "Session " session-name " created and started")}
          {:status "error" :error (str "Unexpected status: " (:status response))}))
      (catch Exception e
        {:status "error" :error (.getMessage e)}))))

(defn stop-session
  "Stops/Deletes a WAHA session."
  [session-name]
  (let [base-url (or (System/getenv "WAHA_API_URL") "http://localhost:8080/waha")
        url (str base-url "/api/sessions/" session-name)
        api-key (config/get-key :waha-api-key)]
    (try
      (let [response (http/delete url
                                  {:accept :json
                                   :headers (when api-key {"X-Api-Key" api-key})})]
        (if (contains? #{200 201 204} (:status response))
          {:status "success" :message (str "Session " session-name " stopped/deleted")}
          {:status "error" :error (str "Unexpected status: " (:status response))}))
      (catch Exception e
        {:status "error" :error (.getMessage e)}))))

(defn sleep [ms]
  (Thread/sleep ms))

(defn restart-session
  "Restarts a WAHA session (stop, wait 5s, start)."
  [session-name]
  (log/info "Restarting WAHA session:" session-name)
  (stop-session session-name)
  (log/info "Waiting 5 seconds for cleanup...")
  (sleep 5000)
  (start-session session-name))

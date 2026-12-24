(ns api-peladaapp.adapters.youtube
  (:require
   [api-peladaapp.config :as config]
   [api-peladaapp.logic.youtube :as logic.youtube]
   [clj-http.client :as http]
   [clojure.data.json :as json]
   [clojure.string :as str]
   [clojure.tools.logging :as log]))

(def ^:private youtube-api-base "https://www.googleapis.com/youtube/v3")

(defn- api-get [path query-params]
  (when-let [api-key (not-empty (config/get-key :youtube-api-key))]
    (let [resp (http/get (str youtube-api-base path)
                         {:query-params (assoc query-params :key api-key)
                          :socket-timeout 10000
                          :connection-timeout 5000
                          :throw-exceptions false})]
      (if (= 200 (:status resp))
        (json/read-str (:body resp) :key-fn keyword)
        (do
          (log/warn "YouTube API request failed" path "status=" (:status resp) "body=" (:body resp))
          nil)))))

(defn resolve-channel-id
  "Resolves a YouTube channel URL, @handle, or UC... ID to a canonical UC... channel ID.
   Returns nil if invalid or if resolution via API fails."
  [input]
  (when-let [{:keys [type value]} (logic.youtube/parse-channel-input input)]
    (case type
      :id value
      :handle (some-> (api-get "/channels" {:part "id" :forHandle value})
                      :items
                      first
                      :id))))

(defn fetch-recent-channel-videos
  "Fetches up to 10 recent videos from a channel's uploads playlist, including snippet and liveStreamingDetails.
   Returns nil on API failure or missing key, and [] when the channel has no videos."
  [channel-id]
  (when-let [playlist-id (logic.youtube/uploads-playlist-id channel-id)]
    (when-let [playlist-resp (api-get "/playlistItems" {:part "contentDetails"
                                                        :playlistId playlist-id
                                                        :maxResults 10})]
      (let [video-ids (->> (:items playlist-resp)
                           (keep #(get-in % [:contentDetails :videoId]))
                           distinct)]
        (if (empty? video-ids)
          []
          (some-> (api-get "/videos" {:part "snippet,contentDetails,liveStreamingDetails"
                                      :id (str/join "," video-ids)})
                  :items))))))

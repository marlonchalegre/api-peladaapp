(ns api-peladaapp.models.pelada
  (:require
   [schema.core :as s]))

(s/defschema Pelada
  {:id (s/maybe s/Uuid)
   :organization-id s/Uuid
   :scheduled-at s/Str
   :status (s/maybe s/Str)
   :num-teams (s/maybe s/Int)
   :players-per-team (s/maybe s/Int)
   (s/optional-key :max-players) (s/maybe s/Int)
   (s/optional-key :location) (s/maybe s/Str)
   (s/optional-key :confirmed-count) (s/maybe s/Int)
   (s/optional-key :confirmed-preview) (s/maybe s/Str)
   :fixed-goalkeepers (s/maybe s/Bool)
   :home-fixed-goalkeeper-id (s/maybe s/Uuid)
   :away-fixed-goalkeeper-id (s/maybe s/Uuid)
   :closed-at (s/maybe s/Any)
   (s/optional-key :notify-casual-players) (s/maybe s/Bool)
   (s/optional-key :timer-started-at) (s/maybe s/Any)
   (s/optional-key :timer-accumulated-ms) (s/maybe s/Int)
   (s/optional-key :timer-status) (s/maybe s/Str)
   (s/optional-key :user-attendance-status) (s/maybe s/Str)
   (s/optional-key :format) (s/maybe s/Str)
   (s/optional-key :format-config) (s/maybe {s/Any s/Any})
   (s/optional-key :youtube-video-id) (s/maybe s/Str)
   (s/optional-key :video-offset-ms) (s/maybe s/Int)
   (s/optional-key :last-video-check-at) (s/maybe s/Any)
   (s/optional-key :youtube-channel-id) (s/maybe s/Str)})


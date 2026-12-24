(ns api-peladaapp.requests.organization
  (:require
   [schema.core :as s]))

(s/defschema CreateOrganizationRequest
  {:name s/Str
   (s/optional-key :priority_confirmation_limit_hours) (s/maybe s/Int)
   (s/optional-key :default_max_players) (s/maybe s/Int)
   (s/optional-key :default_location) (s/maybe s/Str)
   (s/optional-key :youtube_channel_url) (s/maybe s/Str)
   (s/optional-key :waha_api_url) (s/maybe s/Str)
   (s/optional-key :waha_instance) (s/maybe s/Str)
   (s/optional-key :waha_group_id) (s/maybe s/Str)
   (s/optional-key :waha_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_start_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_end_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_attendance_reminder_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_vote_reminder_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_vote_ended_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_use_all_mention) (s/maybe s/Bool)})

(s/defschema UpdateOrganizationRequest
  {:name s/Str
   (s/optional-key :priority_confirmation_limit_hours) (s/maybe s/Int)
   (s/optional-key :default_max_players) (s/maybe s/Int)
   (s/optional-key :default_location) (s/maybe s/Str)
   (s/optional-key :youtube_channel_url) (s/maybe s/Str)
   (s/optional-key :waha_api_url) (s/maybe s/Str)
   (s/optional-key :waha_instance) (s/maybe s/Str)
   (s/optional-key :waha_group_id) (s/maybe s/Str)
   (s/optional-key :waha_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_start_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_end_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_attendance_reminder_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_vote_reminder_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_vote_ended_msg_enabled) (s/maybe s/Bool)
   (s/optional-key :waha_use_all_mention) (s/maybe s/Bool)})

(ns aishell.update-check-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]
            [aishell.update-check :as update-check]
            [aishell.util :as util]))

(defn- with-global-config
  "Run f with a temp home whose ~/.aishell/config.yaml holds yaml, and a fresh state dir."
  [yaml f]
  (let [home (str (fs/create-temp-dir))
        state (str (fs/create-temp-dir))]
    (try
      (fs/create-dirs (fs/path home ".aishell"))
      (spit (str (fs/path home ".aishell" "config.yaml")) yaml)
      (with-redefs [util/get-home (constantly home)
                    util/state-dir (constantly state)]
        (f))
      (finally
        (fs/delete-tree home)
        (fs/delete-tree state)))))

(defn- load-config [yaml]
  (with-global-config yaml #(#'update-check/load-global-update-check-config)))

(deftest a-null-field-counts-as-unset
  (testing "enabled: ~ leaves the check on"
    (is (= {:enabled true :interval_days update-check/default-interval-days}
           (load-config "update_check:\n  enabled: ~\n"))))
  (testing "interval_days: ~ falls back to the default interval"
    (is (= {:enabled true :interval_days update-check/default-interval-days}
           (load-config "update_check:\n  interval_days: ~\n"))))
  (testing "a set field next to a null one is kept"
    (is (= {:enabled false :interval_days update-check/default-interval-days}
           (load-config "update_check:\n  enabled: false\n  interval_days: ~\n")))
    (is (= {:enabled true :interval_days 7}
           (load-config "update_check:\n  enabled: ~\n  interval_days: 7\n")))))

(deftest a-null-interval-still-runs-a-due-check
  (let [fetched (atom false)]
    (with-global-config "update_check:\n  interval_days: ~\n"
      (fn []
        (fs/create-dirs (util/state-dir))
        (spit (update-check/state-file)
              (pr-str {:last-check (str (.minus (java.time.Instant/now)
                                                (java.time.Duration/ofDays 2)))}))
        (with-redefs [update-check/fetch-latest-version-with-timeout
                      (fn [] (reset! fetched true) nil)]
          (update-check/maybe-check-for-update "1.0.0"))))
    (is @fetched)))

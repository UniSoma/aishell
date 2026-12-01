(ns aishell.docker-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.process :as p]
            [aishell.docker :as docker]))

(deftest image-id-reads-the-docker-image-id
  (testing "a present image returns its trimmed ID"
    (with-redefs [p/shell (fn [_opts & args]
                            (is (= ["docker" "inspect" "--format={{.Id}}" "aishell:base"] args))
                            {:exit 0 :out "sha256:abc\n"})]
      (is (= "sha256:abc" (docker/image-id "aishell:base")))))
  (testing "a missing image returns nil"
    (with-redefs [p/shell (fn [& _] {:exit 1 :out ""})]
      (is (nil? (docker/image-id "aishell:base")))))
  (testing "a failing docker call returns nil"
    (with-redefs [p/shell (fn [& _] (throw (ex-info "no docker" {})))]
      (is (nil? (docker/image-id "aishell:base"))))))

(deftest running-mount-sources-reads-every-running-containers-mounts
  (testing "the mount sources of each running container"
    (with-redefs [docker/docker-available? (constantly true)
                  docker/docker-running? (constantly true)
                  p/shell (fn [_opts & args]
                            (case (second args)
                              "ps" {:exit 0 :out "c1\nc2\n"}
                              "inspect" (do (is (= ["c1" "c2"] (take-last 2 args)))
                                            {:exit 0 :out "/a/b\n\n/c\n"})))]
      (is (= {:sources #{"/a/b" "/c"}} (docker/running-mount-sources)))))
  (testing "no running container reads no mounts"
    (with-redefs [docker/docker-available? (constantly true)
                  docker/docker-running? (constantly true)
                  p/shell (fn [_opts & args]
                            (is (= "ps" (second args)))
                            {:exit 0 :out ""})]
      (is (= {:sources #{}} (docker/running-mount-sources)))))
  (testing "without docker or its daemon, nothing runs"
    (with-redefs [docker/docker-available? (constantly false)]
      (is (= {:sources #{}} (docker/running-mount-sources))))
    (with-redefs [docker/docker-available? (constantly true)
                  docker/docker-running? (constantly false)]
      (is (= {:sources #{}} (docker/running-mount-sources)))))
  (testing "a failing docker ps or inspect is an error"
    (with-redefs [docker/docker-available? (constantly true)
                  docker/docker-running? (constantly true)
                  p/shell (fn [& _] {:exit 1 :out "" :err "permission denied"})]
      (is (re-find #"permission denied" (:error (docker/running-mount-sources)))))
    (with-redefs [docker/docker-available? (constantly true)
                  docker/docker-running? (constantly true)
                  p/shell (fn [_opts & args]
                            (if (= "ps" (second args))
                              {:exit 0 :out "c1\n"}
                              {:exit 1 :out "" :err "no such container"}))]
      (is (:error (docker/running-mount-sources))))))

exclude :test_io_close_blocking_thread, "on Linux, a thread blocked reading the IO sees EOF or stays blocked instead of raising IOError when it is closed"
exclude :test_io_close_blocking_fiber, "Thread#status is 'sleep' while one of its fibers runs, so the test can close the IO before the fiber waits on it"

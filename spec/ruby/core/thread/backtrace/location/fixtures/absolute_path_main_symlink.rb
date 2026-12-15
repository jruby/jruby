File.unlink(__FILE__) if File.symlink?(__FILE__)
puts caller_locations(0)[0].absolute_path
